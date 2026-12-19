/*
 * 职责：拥有公司生命周期状态、generation/day 转换、快照恢复和跨市场覆盖证据。
 * 输入/输出：消费公司市场观察批次和显式结算/终止命令，发布不可变生命周期状态、事件与快照。
 * 状态机：批量观察必须按同一 generation/day 幂等推进；冲突、重放或部分公司失败不得发布半状态。
 * 线程/持久化：共享状态由单一逻辑写线程推进；快照通过显式 codec 持久化，恢复前必须重验哈希和时钟。
 * 已知风险：历史观察顺序和缺失市场证据会影响退市判断，跨多公司长周期行为仍需集成测试保护。
 */

package org.sectorbourse.modules.company;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogAliasV1;
import org.sectorbourse.contracts.company.CompanyCatalogIdentityModeV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBatchRecordV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleEventV1;
import org.sectorbourse.contracts.company.CompanyLifecycleHashV1;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationPort;
import org.sectorbourse.contracts.company.CompanyLifecycleMutationResultV1;
import org.sectorbourse.contracts.company.CompanyLifecyclePolicyV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleRegistryPort;
import org.sectorbourse.contracts.company.CompanyLifecycleRuntimePortV1;
import org.sectorbourse.contracts.company.CompanyLifecycleSettlementPort;
import org.sectorbourse.contracts.company.CompanyLifecycleSnapshotV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.CompanyMarketObservationV1;
import org.sectorbourse.contracts.company.CompanyMarketOwnership;
import org.sectorbourse.contracts.company.CompanyMarketVisibility;
import org.sectorbourse.contracts.company.CompanyObservationBatchV1;
import org.sectorbourse.contracts.company.CompanyScanStatus;
import org.sectorbourse.contracts.company.HistoryMaturity;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.company.MarketExistence;
import org.sectorbourse.contracts.company.ObservationQuality;
import org.sectorbourse.contracts.company.OwnershipReview;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/**
 * 内存中、独立于游戏的 NPC 公司生命周期内核。
 *
 * <p>该服务将标准化观察结果汇总到派系部门联盟或符合条件的组织中 独立市场公司。每个状态和事件突变都经过验证和预先构建 在最后一部分在一个共享突变屏障下发布不可变引用之前。它
 * 不包含游戏API、UI、账本、索赔、份额、股息或债务行为。
 */
public final class InMemoryCompanyLifecycleService
    implements CompanyLifecycleRuntimePortV1,
        CompanyLifecycleMutationPort,
        CompanyLifecycleRegistryPort,
        CompanyLifecycleSettlementPort {
  private final MutationBarrierV1 mutationBarrier;
  private final CompanyCatalogV1 companyCatalog;
  private Map<String, CompanyLifecycleStateV1> states =
      new TreeMap<String, CompanyLifecycleStateV1>();
  private Map<String, BatchRecord> batches = new TreeMap<String, BatchRecord>();
  private Map<String, CompanyLifecycleEventV1> eventsByKey =
      new TreeMap<String, CompanyLifecycleEventV1>();
  private List<CompanyLifecycleEventV1> events = new ArrayList<CompanyLifecycleEventV1>();
  private long environmentGeneration = -1L;

  /**
   * 在共享进程本地屏障上创建一个生命周期内核。
   *
   * @param mutationBarrier 与读取和改变此服务的调用者共享的聚合屏障
   * @throws NullPointerException 如果 {@code mutationBarrier} 是 {@code null}
   */
  public InMemoryCompanyLifecycleService(MutationBarrierV1 mutationBarrier) {
    this(mutationBarrier, CompanyCatalogV1.empty());
  }

  /**
   * 在共享屏障上创建带公司目录的生命周期内核。
   *
   * @param mutationBarrier 与读取和改变此服务的调用者共享的聚合屏障
   * @param companyCatalog 新公司身份使用的当前公司目录
   */
  public InMemoryCompanyLifecycleService(
      MutationBarrierV1 mutationBarrier, CompanyCatalogV1 companyCatalog) {
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.companyCatalog = Objects.requireNonNull(companyCatalog, "companyCatalog");
  }

  /** {@inheritDoc} */
  @Override
  public CompanyLifecycleMutationResultV1 observe(
      CompanyObservationBatchV1 batch, CompanyLifecyclePolicyV1 policy) {
    Objects.requireNonNull(batch, "batch");
    Objects.requireNonNull(policy, "policy");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      BatchRecord previous = batches.get(batch.idempotencyKey());
      if (previous != null) {
        if (previous.batch.equals(batch) && previous.policyHash.equals(policy.policyHash())) {
          return CompanyLifecycleMutationResultV1.replayed(previous.events);
        }
        return CompanyLifecycleMutationResultV1.conflict();
      }
      if (batch.scanStatus() != CompanyScanStatus.COMPLETE || !batch.adapterEnabled()) {
        Map<String, BatchRecord> candidateBatches = new TreeMap<String, BatchRecord>(batches);
        candidateBatches.put(
            batch.idempotencyKey(),
            new BatchRecord(
                batch, policy.policyHash(), Collections.<CompanyLifecycleEventV1>emptyList()));
        batches = candidateBatches;
        return CompanyLifecycleMutationResultV1.applied(
            Collections.<CompanyLifecycleEventV1>emptyList());
      }

      Map<String, CompanyLifecycleStateV1> candidateStates =
          new TreeMap<String, CompanyLifecycleStateV1>(states);
      Map<String, String> companyByMarket = indexCompanyByMarket(candidateStates);
      Map<String, List<CompanyMarketObservationV1>> observationsByCompany =
          new TreeMap<String, List<CompanyMarketObservationV1>>();
      List<CompanyMarketObservationV1> newObservations =
          new ArrayList<CompanyMarketObservationV1>();
      for (CompanyMarketObservationV1 observation : batch.observations()) {
        String companyId = companyByMarket.get(marketInstanceKey(observation));
        if (companyId != null) {
          addObservation(observationsByCompany, companyId, observation);
        } else if (observation.ownership() == CompanyMarketOwnership.NPC
            && observation.visibility() == CompanyMarketVisibility.VISIBLE) {
          newObservations.add(observation);
        }
      }
      List<List<CompanyMarketObservationV1>> newCompanyGroups =
          new ArrayList<List<CompanyMarketObservationV1>>();
      for (List<CompanyMarketObservationV1> group :
          groupNewObservations(newObservations).values()) {
        CompanyMarketObservationV1 first = group.get(0);
        Aggregate groupAggregate = aggregate(group);
        boolean independent = shouldSplitIndependent(group, groupAggregate, policy);
        CompanyAggregationKindV1 kind =
            independent
                ? CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY
                : CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM;
        Optional<String> independentMarketId =
            independent ? Optional.of(first.marketId()) : Optional.<String>empty();
        CompanyLifecycleStateV1 existing =
            findIdentityMatch(candidateStates, kind, first, independentMarketId);
        if (existing == null) {
          newCompanyGroups.add(group);
        } else {
          for (CompanyMarketObservationV1 observation : group) {
            addObservation(observationsByCompany, existing.identity().companyId(), observation);
          }
        }
      }

      boolean environmentChanged =
          environmentGeneration >= 0L && environmentGeneration != batch.environmentGeneration();
      List<CompanyLifecycleEventV1> pending = new ArrayList<CompanyLifecycleEventV1>();
      for (CompanyLifecycleStateV1 before :
          new ArrayList<CompanyLifecycleStateV1>(states.values())) {
        List<CompanyMarketObservationV1> observed =
            observationsByCompany.get(before.identity().companyId());
        Transition transition = null;
        if (observed != null && !observed.isEmpty()) {
          transition = updatePresent(before, observed, batch, policy, environmentChanged);
        } else if (environmentChanged) {
          transition = resetEnvironment(before, policy);
        } else if (batch.baselineReady()) {
          transition = updateMissing(before, batch, policy);
        }
        if (transition != null && !transition.after.equals(before)) {
          candidateStates.put(before.identity().companyId(), transition.after);
          pending.add(
              event(batch, policy, Optional.of(before), transition.after, transition.reasonCode));
        }
      }

      for (List<CompanyMarketObservationV1> group : newCompanyGroups) {
        CompanyMarketObservationV1 first = group.get(0);
        Aggregate aggregate = aggregate(group);
        boolean independent = shouldSplitIndependent(group, aggregate, policy);
        CompanyAggregationKindV1 kind =
            independent
                ? CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY
                : CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM;
        Optional<String> independentMarketId =
            independent ? Optional.of(first.marketId()) : Optional.<String>empty();
        CompanyIdentityV1 identity = createIdentity(kind, first, independentMarketId);
        CompanyLifecycleStateV1 created =
            newState(identity, group, batch, policy, aggregate, environmentChanged);
        candidateStates.put(created.identity().companyId(), created);
        pending.add(
            event(
                batch,
                policy,
                Optional.<CompanyLifecycleStateV1>empty(),
                created,
                created.listed()
                    ? CompanyLifecycleReasonCodeV1.COMPANY_LISTED
                    : CompanyLifecycleReasonCodeV1.COMPANY_REGISTERED));
      }

      List<CompanyLifecycleEventV1> candidateEvents =
          new ArrayList<CompanyLifecycleEventV1>(events);
      Map<String, CompanyLifecycleEventV1> candidateEventsByKey =
          new TreeMap<String, CompanyLifecycleEventV1>(eventsByKey);
      for (CompanyLifecycleEventV1 event : pending) {
        CompanyLifecycleEventV1 existing = candidateEventsByKey.get(event.idempotencyKey());
        if (existing != null && !existing.equals(event)) {
          return CompanyLifecycleMutationResultV1.conflict();
        }
        candidateEvents.add(event);
        candidateEventsByKey.put(event.idempotencyKey(), event);
      }
      Map<String, BatchRecord> candidateBatches = new TreeMap<String, BatchRecord>(batches);
      candidateBatches.put(
          batch.idempotencyKey(), new BatchRecord(batch, policy.policyHash(), pending));

      states = candidateStates;
      events = candidateEvents;
      eventsByKey = candidateEventsByKey;
      batches = candidateBatches;
      environmentGeneration = batch.environmentGeneration();
      return CompanyLifecycleMutationResultV1.applied(pending);
    } catch (RuntimeException exception) {
      return CompanyLifecycleMutationResultV1.rejected(
          CompanyLifecycleReasonCodeV1.INVALID_OBSERVATION);
    } finally {
      lease.close();
    }
  }

  /**
   * 标记一项生命周期工具已结算，不会产生现金、索赔或债务副作用。
   *
   * @param companyId 公司标识
   * @param gameDay 非负比赛日
   * @param sourceObservationHash 源证据哈希
   * @param idempotencyKey 稳定命令键 用于过渡的 @param policy 政策
   * @return 应用、重播、冲突或拒绝结果
   */
  public CompanyLifecycleMutationResultV1 markSettled(
      String companyId,
      long gameDay,
      String sourceObservationHash,
      String idempotencyKey,
      CompanyLifecyclePolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      CompanyLifecycleStateV1 before = requireState(companyId);
      CompanyLifecycleEventV1 existing = eventsByKey.get(idempotencyKey);
      if (existing != null) {
        return directRequestMatches(
                existing,
                companyId,
                gameDay,
                sourceObservationHash,
                policy,
                CompanyLifecycleReasonCodeV1.INSTRUMENT_SETTLED)
            ? CompanyLifecycleMutationResultV1.replayed(Collections.singletonList(existing))
            : CompanyLifecycleMutationResultV1.conflict();
      }
      if (before.instrumentLifecycle() == InstrumentLifecycle.SETTLED) {
        return CompanyLifecycleMutationResultV1.rejected(
            CompanyLifecycleReasonCodeV1.INVALID_OBSERVATION);
      }
      CompanyLifecycleStateV1 after = settled(before, policy.policyHash());
      CompanyLifecycleEventV1 event =
          directEvent(
              before,
              after,
              gameDay,
              sourceObservationHash,
              idempotencyKey,
              policy.policyHash(),
              CompanyLifecycleReasonCodeV1.INSTRUMENT_SETTLED);
      commitDirect(after, event);
      return CompanyLifecycleMutationResultV1.applied(Collections.singletonList(event));
    } catch (RuntimeException exception) {
      return CompanyLifecycleMutationResultV1.rejected(
          CompanyLifecycleReasonCodeV1.INVALID_OBSERVATION);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public CompanySettlementCandidate prepareSettled(
      String companyId,
      String expectedStateHash,
      String settlementId,
      String settlementEvidenceHash,
      long gameDay) {
    Objects.requireNonNull(companyId, "companyId");
    Objects.requireNonNull(expectedStateHash, "expectedStateHash");
    Objects.requireNonNull(settlementId, "settlementId");
    Objects.requireNonNull(settlementEvidenceHash, "settlementEvidenceHash");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      CompanyLifecycleStateV1 before = requireState(companyId);
      CompanyLifecycleEventV1 existing = eventsByKey.get(settlementId);
      if (existing != null) {
        if (!existing.companyId().equals(companyId)
            || existing.gameDay() != gameDay
            || !existing.sourceObservationHash().equals(settlementEvidenceHash)
            || !existing.policyHash().equals(before.policyHash())
            || existing.reasonCode() != CompanyLifecycleReasonCodeV1.INSTRUMENT_SETTLED) {
          throw new IllegalArgumentException("company settlement idempotency conflict");
        }
        return new StagedSettlementCandidate(this, before, existing, true);
      }
      if (!before.stateHash().equals(expectedStateHash)) {
        throw new IllegalArgumentException("company settlement state hash mismatch");
      }
      if (before.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING || before.listed()) {
        throw new IllegalStateException("company is not pending final delisting settlement");
      }
      CompanyLifecycleStateV1 after = settled(before, before.policyHash());
      CompanyLifecycleEventV1 event =
          directEvent(
              before,
              after,
              gameDay,
              settlementEvidenceHash,
              settlementId,
              before.policyHash(),
              CompanyLifecycleReasonCodeV1.INSTRUMENT_SETTLED);
      return new StagedSettlementCandidate(this, after, event, false);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public void publishPrepared(CompanySettlementCandidate candidate) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      StagedSettlementCandidate checked = requireSettlementCandidate(candidate);
      if (checked.idempotent) {
        return;
      }
      if (checked.published
          || states != checked.baseStates
          || events != checked.baseEvents
          || eventsByKey != checked.baseEventsByKey) {
        throw new IllegalStateException("company settlement candidate became stale");
      }
      Map<String, CompanyLifecycleStateV1> nextStates =
          new TreeMap<String, CompanyLifecycleStateV1>(checked.baseStates);
      nextStates.put(checked.after.identity().companyId(), checked.after);
      List<CompanyLifecycleEventV1> nextEvents =
          new ArrayList<CompanyLifecycleEventV1>(checked.baseEvents);
      nextEvents.add(checked.event);
      Map<String, CompanyLifecycleEventV1> nextEventsByKey =
          new TreeMap<String, CompanyLifecycleEventV1>(checked.baseEventsByKey);
      nextEventsByKey.put(checked.event.idempotencyKey(), checked.event);
      states = nextStates;
      events = nextEvents;
      eventsByKey = nextEventsByKey;
      checked.published = true;
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public void rollbackPrepared(CompanySettlementCandidate candidate) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      StagedSettlementCandidate checked = requireSettlementCandidate(candidate);
      if (!checked.published) {
        return;
      }
      if (!checked.after.equals(states.get(checked.after.identity().companyId()))
          || !events.contains(checked.event)) {
        throw new IllegalStateException("company settlement rollback observed later state");
      }
      states = checked.baseStates;
      events = checked.baseEvents;
      eventsByKey = checked.baseEventsByKey;
      checked.published = false;
    } finally {
      lease.close();
    }
  }

  /**
   * 在稳定窗口后明确解决所有权审查。
   *
   * <p>稳定的观察结果永远不会自动解决审核问题。调用者必须提交此信息 满足策略窗口后的显式命令。
   *
   * @param companyId 公司标识
   * @param gameDay 非负比赛日
   * @param sourceObservationHash 源证据哈希
   * @param idempotencyKey 稳定命令键 用于过渡的 @param policy 政策
   * @return 应用、重播、冲突或拒绝结果
   */
  public CompanyLifecycleMutationResultV1 resolveOwnership(
      String companyId,
      long gameDay,
      String sourceObservationHash,
      String idempotencyKey,
      CompanyLifecyclePolicyV1 policy) {
    Objects.requireNonNull(policy, "policy");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      CompanyLifecycleStateV1 before = requireState(companyId);
      CompanyLifecycleStateV1 candidate = ownershipResolved(before, policy);
      CompanyLifecycleEventV1 existing = eventsByKey.get(idempotencyKey);
      if (existing != null) {
        return directRequestMatches(
                existing,
                companyId,
                gameDay,
                sourceObservationHash,
                policy,
                CompanyLifecycleReasonCodeV1.OWNERSHIP_REVIEW_RESOLVED)
            ? CompanyLifecycleMutationResultV1.replayed(Collections.singletonList(existing))
            : CompanyLifecycleMutationResultV1.conflict();
      }
      if (before.ownershipReview() != OwnershipReview.REVIEW) {
        return CompanyLifecycleMutationResultV1.rejected(
            CompanyLifecycleReasonCodeV1.INVALID_OBSERVATION);
      }
      if (before.consecutiveOwnershipStableScans() < policy.ownershipResolutionStableScans()) {
        return CompanyLifecycleMutationResultV1.rejected(
            CompanyLifecycleReasonCodeV1.INVALID_OBSERVATION);
      }
      CompanyLifecycleEventV1 event =
          directEvent(
              before,
              candidate,
              gameDay,
              sourceObservationHash,
              idempotencyKey,
              policy.policyHash(),
              CompanyLifecycleReasonCodeV1.OWNERSHIP_REVIEW_RESOLVED);
      commitDirect(candidate, event);
      return CompanyLifecycleMutationResultV1.applied(Collections.singletonList(event));
    } catch (RuntimeException exception) {
      return CompanyLifecycleMutationResultV1.rejected(
          CompanyLifecycleReasonCodeV1.INVALID_OBSERVATION);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public Optional<CompanyLifecycleStateV1> find(String companyId) {
    Objects.requireNonNull(companyId, "companyId");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.ofNullable(states.get(companyId));
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyLifecycleStateV1> all() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Collections.unmodifiableList(new ArrayList<CompanyLifecycleStateV1>(states.values()));
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyLifecycleStateV1> byFaction(String factionId) {
    Objects.requireNonNull(factionId, "factionId");
    return filter(new FactionPredicate(factionId));
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyLifecycleStateV1> bySector(String normalizedSector) {
    Objects.requireNonNull(normalizedSector, "normalizedSector");
    return filter(new SectorPredicate(normalizedSector));
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyLifecycleStateV1> byMarket(String marketId) {
    Objects.requireNonNull(marketId, "marketId");
    return filter(new MarketPredicate(marketId));
  }

  /** {@inheritDoc} */
  @Override
  public List<CompanyLifecycleEventV1> events(String companyId) {
    Objects.requireNonNull(companyId, "companyId");
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      List<CompanyLifecycleEventV1> result = new ArrayList<CompanyLifecycleEventV1>();
      for (CompanyLifecycleEventV1 event : events) {
        if (event.companyId().equals(companyId)) {
          result.add(event);
        }
      }
      return Collections.unmodifiableList(result);
    } finally {
      lease.close();
    }
  }

  /** {@inheritDoc} */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  @Override
  public void bindAuthority(
      org.sectorbourse.contracts.company.CompanyLifecycleAuthorityPortV1 authority) {
    throw new UnsupportedOperationException(
        "in-memory test owner cannot bind an external authority");
  }

  /**
   * 捕获完整的已提交生命周期状态。
   *
   * @return 不可变的规范快照
   */
  public CompanyLifecycleSnapshotV1 captureSnapshot() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      List<CompanyLifecycleBatchRecordV1> batchRecords =
          new ArrayList<CompanyLifecycleBatchRecordV1>(batches.size());
      for (BatchRecord record : batches.values()) {
        batchRecords.add(record.asContract());
      }
      return new CompanyLifecycleSnapshotV1(
          new ArrayList<CompanyLifecycleStateV1>(states.values()),
          events,
          batchRecords,
          environmentGeneration);
    } finally {
      lease.close();
    }
  }

  /**
   * 将一个完整的生命周期快照恢复到空所有者上。
   *
   * @param mutationBarrier 精确共享聚合屏障
   * @param snapshot 完整的规范生命周期快照
   * @return 恢复生命周期所有者
   * @throws IllegalArgumentException 如果快照无法精确往返
   */
  public static InMemoryCompanyLifecycleService restoreSnapshot(
      MutationBarrierV1 mutationBarrier, CompanyLifecycleSnapshotV1 snapshot) {
    return restoreSnapshot(mutationBarrier, snapshot, CompanyCatalogV1.empty());
  }

  /**
   * 将一个完整的生命周期快照恢复到带公司目录的新所有者上。
   *
   * @param mutationBarrier 精确共享聚合屏障
   * @param snapshot 完整的规范生命周期快照
   * @param companyCatalog 后续新公司身份使用的当前公司目录
   * @return 恢复生命周期所有者
   */
  public static InMemoryCompanyLifecycleService restoreSnapshot(
      MutationBarrierV1 mutationBarrier,
      CompanyLifecycleSnapshotV1 snapshot,
      CompanyCatalogV1 companyCatalog) {
    Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    Objects.requireNonNull(snapshot, "snapshot");
    Objects.requireNonNull(companyCatalog, "companyCatalog");
    CompanyCatalogV1 effectiveCatalog =
        CompanyCatalogIdentityModeV1.catalogContinuationEnabled(snapshot)
            ? companyCatalog
            : CompanyCatalogV1.empty();
    InMemoryCompanyLifecycleService restored =
        new InMemoryCompanyLifecycleService(mutationBarrier, effectiveCatalog);
    for (CompanyLifecycleStateV1 state : snapshot.states()) {
      restored.states.put(state.identity().companyId(), state);
    }
    restored.events = new ArrayList<CompanyLifecycleEventV1>(snapshot.events());
    for (CompanyLifecycleEventV1 event : restored.events) {
      restored.eventsByKey.put(event.idempotencyKey(), event);
    }
    for (CompanyLifecycleBatchRecordV1 record : snapshot.batches()) {
      restored.batches.put(
          record.batch().idempotencyKey(),
          new BatchRecord(record.batch(), record.policyHash(), record.events()));
    }
    restored.environmentGeneration = snapshot.environmentGeneration();
    if (!snapshot.equals(restored.captureSnapshot())) {
      throw new IllegalArgumentException("restored company lifecycle snapshot does not match");
    }
    return restored;
  }

  private List<CompanyLifecycleStateV1> filter(StatePredicate predicate) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      List<CompanyLifecycleStateV1> result = new ArrayList<CompanyLifecycleStateV1>();
      for (CompanyLifecycleStateV1 state : states.values()) {
        if (predicate.matches(state)) {
          result.add(state);
        }
      }
      return Collections.unmodifiableList(result);
    } finally {
      lease.close();
    }
  }

  private Transition resetEnvironment(
      CompanyLifecycleStateV1 before, CompanyLifecyclePolicyV1 policy) {
    CompanyLifecycleStateV1 after =
        new CompanyLifecycleStateV1(
            before.identity(),
            before.marketExistence(),
            before.observationQuality(),
            HistoryMaturity.COLD_START,
            before.ownershipReview(),
            before.instrumentLifecycle(),
            false,
            before.lifecycleVersion() + 1L,
            0,
            0,
            0,
            0,
            0,
            0,
            before.lastValidObservationGameDay(),
            before.lastSourceObservationHash(),
            before.marketFingerprintSetHash(),
            before.ownershipEvidenceHash(),
            before.coverage(),
            before.economicFlowProxy(),
            before.assetProxy(),
            before.coveredMarketIds(),
            before.marketObservations(),
            before.missingMarketIds(),
            before.blockers(),
            policy.policyHash());
    return new Transition(after, CompanyLifecycleReasonCodeV1.ENVIRONMENT_RESET);
  }

  private Transition updatePresent(
      CompanyLifecycleStateV1 before,
      List<CompanyMarketObservationV1> observed,
      CompanyObservationBatchV1 batch,
      CompanyLifecyclePolicyV1 policy,
      boolean environmentReset) {
    if (before.instrumentLifecycle() == InstrumentLifecycle.SETTLED) {
      return null;
    }
    List<CompanyMarketObservationV1> present = orderedObservations(observed);
    Map<String, CompanyMarketObservationV1> mergedById =
        observationsById(before.marketObservations());
    for (CompanyMarketObservationV1 observation : present) {
      mergedById.put(observation.marketId(), observation);
    }
    List<CompanyMarketObservationV1> merged = orderedObservations(mergedById.values());
    Set<String> covered = new TreeSet<String>(mergedById.keySet());
    Set<String> presentIds = new TreeSet<String>();
    for (CompanyMarketObservationV1 observation : present) {
      presentIds.add(observation.marketId());
    }
    Set<String> missing = new TreeSet<String>(covered);
    missing.removeAll(presentIds);

    boolean replacementEvidence = hasReplacementEvidence(present);
    boolean identityMismatch =
        isRebirthLike(before.marketExistence()) && hasIdentityMismatch(before, present);
    boolean replaced =
        !environmentReset
            && (replacementEvidence
                || identityMismatch
                || before.marketExistence() == MarketExistence.REPLACED);
    boolean exactRebirth =
        !environmentReset
            && isRebirthLike(before.marketExistence())
            && missing.isEmpty()
            && !identityMismatch
            && fingerprintSet(present).equals(before.marketFingerprintSetHash());

    List<CompanyMarketObservationV1> retained = replaced ? before.marketObservations() : merged;
    Set<String> retainedCovered =
        replaced ? new TreeSet<String>(before.coveredMarketIds()) : new TreeSet<String>(covered);
    Set<String> retainedMissing =
        replaced ? before.missingMarketIds() : Collections.unmodifiableSet(missing);
    String fingerprint = replaced ? before.marketFingerprintSetHash() : fingerprintSet(merged);
    Aggregate aggregate =
        replaced
            ? new Aggregate(before.coverage(), before.economicFlowProxy(), before.assetProxy())
            : aggregate(merged);
    boolean hasUnclassified = false;
    boolean hasNonPublic = false;
    boolean hasPlayerOwned = false;
    boolean hasEligiblePublic = false;
    for (CompanyMarketObservationV1 observation : merged) {
      hasEligiblePublic |= observation.eligibleForDefaultNpcAggregation();
    }
    for (CompanyMarketObservationV1 observation : present) {
      if (observation.ownership() == CompanyMarketOwnership.PLAYER) {
        hasPlayerOwned = true;
      }
      if (observation.visibility() != CompanyMarketVisibility.VISIBLE) {
        hasNonPublic = true;
      }
      if (!observation.sectorClassified()) {
        hasUnclassified = true;
      }
    }

    String ownershipEvidenceHash = CompanyLifecycleHashV1.ownershipEvidenceHash(retained);
    boolean ownershipEvidenceChanged =
        !ownershipEvidenceHash.equals(before.ownershipEvidenceHash());
    boolean ownershipReviewStarted =
        before.ownershipReview() != OwnershipReview.REVIEW && ownershipEvidenceChanged;
    ObservationQuality quality =
        quality(present, batch.gameDay(), before.lastValidObservationGameDay(), true, policy);
    OwnershipReview ownership =
        ownershipReviewStarted ? OwnershipReview.REVIEW : before.ownershipReview();
    boolean ownershipEvidenceComplete =
        missing.isEmpty()
            && quality != ObservationQuality.INVALID
            && quality != ObservationQuality.STALE;
    int ownershipStableScans =
        environmentReset
            ? ownership == OwnershipReview.REVIEW && ownershipEvidenceChanged ? 1 : 0
            : ownershipStableScans(
                before,
                ownership,
                ownershipReviewStarted,
                ownershipEvidenceHash,
                ownershipEvidenceComplete);
    int validWindows =
        environmentReset
            ? 0
            : before.validObservationWindows()
                + (batch.scanStatus() == CompanyScanStatus.COMPLETE
                        && missing.isEmpty()
                        && quality != ObservationQuality.INVALID
                        && quality != ObservationQuality.STALE
                    ? 1
                    : 0);
    int completePresentScans =
        environmentReset ? 0 : missing.isEmpty() ? before.consecutiveCompletePresentScans() + 1 : 0;
    HistoryMaturity maturity = maturity(validWindows, policy);
    MarketExistence existence;
    if (environmentReset) {
      existence = before.marketExistence();
    } else if (replaced) {
      existence = MarketExistence.REPLACED;
    } else if (exactRebirth) {
      existence =
          before.consecutiveRebirthScans() + 1 >= policy.rebirthConsecutiveCompleteScans()
              ? MarketExistence.PRESENT
              : MarketExistence.REBIRTH_CANDIDATE;
    } else if (!missing.isEmpty()) {
      existence = MarketExistence.MISSING_CANDIDATE;
    } else {
      existence = MarketExistence.PRESENT;
    }
    long generation = before.identity().generation();
    if (!environmentReset
        && exactRebirth
        && existence == MarketExistence.PRESENT
        && (before.marketExistence() == MarketExistence.TOMBSTONE_CONFIRMED
            || before.marketExistence() == MarketExistence.REBIRTH_CANDIDATE)
        && before.consecutiveRebirthScans() + 1 >= policy.rebirthConsecutiveCompleteScans()) {
      generation++;
    }
    InstrumentLifecycle lifecycle =
        replaced
            ? InstrumentLifecycle.DELIST_PENDING
            : environmentReset || !hasEligiblePublic
                ? before.instrumentLifecycle()
                : lifecycleAfter(before, existence, aggregate.coverage, policy);
    Set<CompanyLifecycleBlockerV1> blockers =
        blockers(
            existence,
            quality,
            maturity,
            ownership,
            lifecycle,
            aggregate,
            completePresentScans,
            hasUnclassified,
            hasNonPublic,
            hasPlayerOwned,
            !missing.isEmpty(),
            policy);
    if (!missing.isEmpty()) {
      blockers.addAll(before.blockers());
    }
    boolean listed = listedAfter(blockers, completePresentScans, aggregate, policy);
    CompanyLifecycleStateV1 after =
        new CompanyLifecycleStateV1(
            before.identity().withGeneration(generation),
            existence,
            quality,
            maturity,
            ownership,
            lifecycle,
            listed,
            before.lifecycleVersion() + 1L,
            validWindows,
            completePresentScans,
            0,
            environmentReset
                ? 0
                : existence == MarketExistence.REBIRTH_CANDIDATE
                    ? before.consecutiveRebirthScans() + 1
                    : 0,
            ownershipStableScans,
            environmentReset
                ? 0
                : hasEligiblePublic
                        && aggregate.coverage.compareTo(policy.delistReviewCoverageThreshold()) < 0
                    ? before.consecutiveBelowDelistScans() + 1
                    : 0,
            quality == ObservationQuality.INVALID || quality == ObservationQuality.STALE
                ? before.lastValidObservationGameDay()
                : batch.gameDay(),
            quality == ObservationQuality.INVALID || quality == ObservationQuality.STALE
                ? before.lastSourceObservationHash()
                : Optional.of(batch.sourceObservationHash()),
            fingerprint,
            ownershipEvidenceHash,
            aggregate.coverage,
            aggregate.economicFlowProxy,
            aggregate.assetProxy,
            new ArrayList<String>(retainedCovered),
            retained,
            retainedMissing,
            blockers,
            policy.policyHash());
    return new Transition(
        after, reason(before, after, ownershipReviewStarted, hasUnclassified, environmentReset));
  }

  private Transition updateMissing(
      CompanyLifecycleStateV1 before,
      CompanyObservationBatchV1 batch,
      CompanyLifecyclePolicyV1 policy) {
    if (before.instrumentLifecycle() == InstrumentLifecycle.SETTLED
        || before.marketExistence() == MarketExistence.TOMBSTONE_CONFIRMED) {
      return null;
    }
    int missing = before.consecutiveCompleteMissingScans() + 1;
    boolean deletionEvidence = false;
    for (String marketId : before.coveredMarketIds()) {
      if (batch.deletionEvidenceMarketIds().contains(marketId)) {
        deletionEvidence = true;
        break;
      }
    }
    boolean tombstone =
        deletionEvidence && missing >= policy.tombstoneConsecutiveCompleteMissingScans();
    MarketExistence existence =
        tombstone ? MarketExistence.TOMBSTONE_CONFIRMED : MarketExistence.MISSING_CANDIDATE;
    InstrumentLifecycle lifecycle =
        tombstone ? InstrumentLifecycle.DELIST_PENDING : before.instrumentLifecycle();
    Set<CompanyLifecycleBlockerV1> blockers =
        blockers(
            existence,
            ObservationQuality.STALE,
            before.historyMaturity(),
            before.ownershipReview(),
            lifecycle,
            new Aggregate(before.coverage(), before.economicFlowProxy(), before.assetProxy()),
            0,
            false,
            false,
            false,
            true,
            policy);
    blockers.addAll(before.blockers());
    CompanyLifecycleStateV1 after =
        new CompanyLifecycleStateV1(
            before.identity(),
            existence,
            ObservationQuality.STALE,
            before.historyMaturity(),
            before.ownershipReview(),
            lifecycle,
            false,
            before.lifecycleVersion() + 1L,
            before.validObservationWindows(),
            0,
            missing,
            0,
            0,
            before.consecutiveBelowDelistScans(),
            before.lastValidObservationGameDay(),
            before.lastSourceObservationHash(),
            before.marketFingerprintSetHash(),
            before.ownershipEvidenceHash(),
            before.coverage(),
            before.economicFlowProxy(),
            before.assetProxy(),
            before.coveredMarketIds(),
            before.marketObservations(),
            new TreeSet<String>(before.coveredMarketIds()),
            blockers,
            policy.policyHash());
    return new Transition(
        after,
        tombstone
            ? CompanyLifecycleReasonCodeV1.MARKET_TOMBSTONE_CONFIRMED
            : CompanyLifecycleReasonCodeV1.MARKET_MISSING_CANDIDATE);
  }

  private CompanyLifecycleStateV1 newState(
      CompanyIdentityV1 identity,
      List<CompanyMarketObservationV1> observations,
      CompanyObservationBatchV1 batch,
      CompanyLifecyclePolicyV1 policy,
      Aggregate aggregate,
      boolean environmentReset) {
    ObservationQuality quality = quality(observations, batch.gameDay(), -1L, false, policy);
    int validWindows =
        !environmentReset
                && batch.scanStatus() == CompanyScanStatus.COMPLETE
                && quality != ObservationQuality.INVALID
                && quality != ObservationQuality.STALE
            ? 1
            : 0;
    int completePresentScans = validWindows > 0 ? 1 : 0;
    HistoryMaturity maturity = maturity(validWindows, policy);
    Set<CompanyLifecycleBlockerV1> blockers =
        blockers(
            MarketExistence.PRESENT,
            quality,
            maturity,
            OwnershipReview.NONE,
            InstrumentLifecycle.ACTIVE,
            aggregate,
            completePresentScans,
            hasUnclassified(observations),
            hasNonPublic(observations),
            hasPlayerOwned(observations),
            false,
            policy);
    boolean listed =
        blockers.isEmpty()
            && completePresentScans >= policy.companyListingMinCompleteScans()
            && aggregate.coverage.compareTo(policy.companyListingMinSectorCoverage()) >= 0
            && aggregate.economicFlowProxy >= policy.companyListingMinEconomicFlowProxy()
            && aggregate.assetProxy >= policy.companyListingMinAssetProxy();
    return new CompanyLifecycleStateV1(
        identity,
        MarketExistence.PRESENT,
        quality,
        maturity,
        OwnershipReview.NONE,
        InstrumentLifecycle.ACTIVE,
        listed,
        1L,
        validWindows,
        1,
        0,
        0,
        0,
        0,
        quality == ObservationQuality.INVALID || quality == ObservationQuality.STALE
            ? -1L
            : batch.gameDay(),
        quality == ObservationQuality.INVALID || quality == ObservationQuality.STALE
            ? Optional.<String>empty()
            : Optional.of(batch.sourceObservationHash()),
        fingerprintSet(observations),
        CompanyLifecycleHashV1.ownershipEvidenceHash(observations),
        aggregate.coverage,
        aggregate.economicFlowProxy,
        aggregate.assetProxy,
        marketIds(observations),
        orderedObservations(observations),
        Collections.<String>emptySet(),
        blockers,
        policy.policyHash());
  }

  private static CompanyLifecycleStateV1 ownershipResolved(
      CompanyLifecycleStateV1 before, CompanyLifecyclePolicyV1 policy) {
    return new CompanyLifecycleStateV1(
        before.identity(),
        before.marketExistence(),
        before.observationQuality(),
        before.historyMaturity(),
        OwnershipReview.RESOLVED,
        before.instrumentLifecycle(),
        before.listed(),
        before.lifecycleVersion() + 1L,
        before.validObservationWindows(),
        before.consecutiveCompletePresentScans(),
        before.consecutiveCompleteMissingScans(),
        before.consecutiveRebirthScans(),
        policy.ownershipResolutionStableScans(),
        before.consecutiveBelowDelistScans(),
        before.lastValidObservationGameDay(),
        before.lastSourceObservationHash(),
        before.marketFingerprintSetHash(),
        before.ownershipEvidenceHash(),
        before.coverage(),
        before.economicFlowProxy(),
        before.assetProxy(),
        before.coveredMarketIds(),
        before.marketObservations(),
        before.missingMarketIds(),
        blockersWithoutOwnership(before.blockers()),
        policy.policyHash());
  }

  private static CompanyLifecycleStateV1 settled(
      CompanyLifecycleStateV1 before, String policyHash) {
    Set<CompanyLifecycleBlockerV1> blockers =
        new TreeSet<CompanyLifecycleBlockerV1>(before.blockers());
    blockers.add(CompanyLifecycleBlockerV1.SETTLED);
    return new CompanyLifecycleStateV1(
        before.identity(),
        before.marketExistence(),
        before.observationQuality(),
        before.historyMaturity(),
        before.ownershipReview(),
        InstrumentLifecycle.SETTLED,
        false,
        before.lifecycleVersion() + 1L,
        before.validObservationWindows(),
        before.consecutiveCompletePresentScans(),
        before.consecutiveCompleteMissingScans(),
        before.consecutiveRebirthScans(),
        before.consecutiveOwnershipStableScans(),
        before.consecutiveBelowDelistScans(),
        before.lastValidObservationGameDay(),
        before.lastSourceObservationHash(),
        before.marketFingerprintSetHash(),
        before.ownershipEvidenceHash(),
        before.coverage(),
        before.economicFlowProxy(),
        before.assetProxy(),
        before.coveredMarketIds(),
        before.marketObservations(),
        before.missingMarketIds(),
        blockers,
        policyHash);
  }

  private static Set<CompanyLifecycleBlockerV1> blockersWithoutOwnership(
      Set<CompanyLifecycleBlockerV1> source) {
    Set<CompanyLifecycleBlockerV1> result = new TreeSet<CompanyLifecycleBlockerV1>(source);
    result.remove(CompanyLifecycleBlockerV1.OWNERSHIP_REVIEW);
    return result;
  }

  private static int ownershipStableScans(
      CompanyLifecycleStateV1 before,
      OwnershipReview ownership,
      boolean ownershipReviewStarted,
      String ownershipEvidenceHash,
      boolean ownershipEvidenceComplete) {
    if (ownership != OwnershipReview.REVIEW) {
      return before.consecutiveOwnershipStableScans();
    }
    if (!ownershipEvidenceComplete) {
      return 0;
    }
    if (ownershipReviewStarted) {
      return 1;
    }
    if (!ownershipEvidenceHash.equals(before.ownershipEvidenceHash())) {
      return 0;
    }
    return before.consecutiveOwnershipStableScans() + 1;
  }

  private static InstrumentLifecycle lifecycleAfter(
      CompanyLifecycleStateV1 before,
      MarketExistence existence,
      RatePpm coverage,
      CompanyLifecyclePolicyV1 policy) {
    if (existence == MarketExistence.REPLACED) {
      return InstrumentLifecycle.DELIST_PENDING;
    }
    if (coverage.compareTo(policy.delistReviewCoverageThreshold()) < 0) {
      if (before.consecutiveBelowDelistScans() + 1
          >= policy.delistReviewConsecutiveCompleteScans()) {
        return InstrumentLifecycle.DELIST_PENDING;
      }
      return InstrumentLifecycle.SUSPENDED;
    }
    if (coverage.compareTo(policy.suspensionCoverageThreshold()) < 0) {
      return InstrumentLifecycle.SUSPENDED;
    }
    return InstrumentLifecycle.ACTIVE;
  }

  private static boolean listedAfter(
      Set<CompanyLifecycleBlockerV1> blockers,
      int consecutiveCompletePresentScans,
      Aggregate aggregate,
      CompanyLifecyclePolicyV1 policy) {
    return blockers.isEmpty()
        && consecutiveCompletePresentScans >= policy.companyListingMinCompleteScans()
        && aggregate.coverage.compareTo(policy.companyListingMinSectorCoverage()) >= 0
        && aggregate.economicFlowProxy >= policy.companyListingMinEconomicFlowProxy()
        && aggregate.assetProxy >= policy.companyListingMinAssetProxy();
  }

  private static Set<CompanyLifecycleBlockerV1> blockers(
      MarketExistence existence,
      ObservationQuality quality,
      HistoryMaturity maturity,
      OwnershipReview ownership,
      InstrumentLifecycle lifecycle,
      Aggregate aggregate,
      int consecutiveCompletePresentScans,
      boolean hasUnclassified,
      boolean hasNonPublic,
      boolean hasPlayerOwned,
      boolean hasMissingMarkets,
      CompanyLifecyclePolicyV1 policy) {
    Set<CompanyLifecycleBlockerV1> blockers = new TreeSet<CompanyLifecycleBlockerV1>();
    if (hasPlayerOwned) {
      blockers.add(CompanyLifecycleBlockerV1.PLAYER_OWNED_MARKET);
    }
    if (hasNonPublic) {
      blockers.add(CompanyLifecycleBlockerV1.NON_PUBLIC_MARKET);
    }
    if (hasUnclassified) {
      blockers.add(CompanyLifecycleBlockerV1.UNCLASSIFIED_INDUSTRY);
    }
    if (consecutiveCompletePresentScans < policy.companyListingMinCompleteScans()) {
      blockers.add(CompanyLifecycleBlockerV1.INSUFFICIENT_COMPLETE_WINDOW);
    }
    if (aggregate.economicFlowProxy < policy.companyListingMinEconomicFlowProxy()) {
      blockers.add(CompanyLifecycleBlockerV1.INSUFFICIENT_ECONOMIC_FLOW);
    }
    if (aggregate.assetProxy < policy.companyListingMinAssetProxy()) {
      blockers.add(CompanyLifecycleBlockerV1.INSUFFICIENT_ASSET_PROXY);
    }
    if (aggregate.coverage.compareTo(policy.companyListingMinSectorCoverage()) < 0) {
      blockers.add(CompanyLifecycleBlockerV1.INSUFFICIENT_SECTOR_COVERAGE);
    }
    if (quality != ObservationQuality.VALID) {
      blockers.add(CompanyLifecycleBlockerV1.QUALITY_NOT_VALID);
    }
    if (maturity != HistoryMaturity.MATURE) {
      blockers.add(CompanyLifecycleBlockerV1.HISTORY_NOT_MATURE);
    }
    if (ownership == OwnershipReview.REVIEW) {
      blockers.add(CompanyLifecycleBlockerV1.OWNERSHIP_REVIEW);
    }
    if (existence != MarketExistence.PRESENT || hasMissingMarkets) {
      blockers.add(CompanyLifecycleBlockerV1.MARKET_MISSING);
    }
    if (lifecycle == InstrumentLifecycle.SUSPENDED) {
      blockers.add(CompanyLifecycleBlockerV1.INSTRUMENT_SUSPENDED);
    }
    if (lifecycle == InstrumentLifecycle.DELIST_PENDING) {
      blockers.add(CompanyLifecycleBlockerV1.DELIST_PENDING);
    }
    if (lifecycle == InstrumentLifecycle.SETTLED) {
      blockers.add(CompanyLifecycleBlockerV1.SETTLED);
    }
    return blockers;
  }

  private static ObservationQuality quality(
      List<CompanyMarketObservationV1> observations,
      long gameDay,
      long lastValidObservationGameDay,
      boolean hasPriorObservation,
      CompanyLifecyclePolicyV1 policy) {
    if (hasPriorObservation
        && (lastValidObservationGameDay < 0L
            || gameDay - lastValidObservationGameDay > policy.staleAfterGameDays())) {
      return ObservationQuality.STALE;
    }
    boolean degraded = false;
    RatePpm minimum = null;
    for (CompanyMarketObservationV1 observation : observations) {
      if (!observation.readable() || !observation.activeEconomy()) {
        return ObservationQuality.INVALID;
      }
      if (!observation.sectorClassified()) {
        degraded = true;
      }
      minimum =
          minimum == null || observation.coverage().compareTo(minimum) < 0
              ? observation.coverage()
              : minimum;
    }
    if (minimum == null || minimum.compareTo(policy.companyListingMinSectorCoverage()) < 0) {
      return ObservationQuality.DEGRADED;
    }
    return degraded ? ObservationQuality.DEGRADED : ObservationQuality.VALID;
  }

  private static HistoryMaturity maturity(int validWindows, CompanyLifecyclePolicyV1 policy) {
    if (validWindows >= policy.matureHistoryMinValidScans()) {
      return HistoryMaturity.MATURE;
    }
    if (validWindows >= policy.partialHistoryMinValidScans()) {
      return HistoryMaturity.PARTIAL_HISTORY;
    }
    return HistoryMaturity.COLD_START;
  }

  private static Aggregate aggregate(List<CompanyMarketObservationV1> observations) {
    long flow = 0L;
    long assets = 0L;
    RatePpm coverage = null;
    for (CompanyMarketObservationV1 observation : observations) {
      if (!observation.eligibleForDefaultNpcAggregation()) {
        continue;
      }
      flow = Math.addExact(flow, observation.economicFlowProxy());
      assets = Math.addExact(assets, observation.assetProxy());
      coverage =
          coverage == null || observation.coverage().compareTo(coverage) < 0
              ? observation.coverage()
              : coverage;
    }
    if (coverage == null) {
      coverage = RatePpm.ofUnitInterval(0L);
    }
    return new Aggregate(coverage, flow, assets);
  }

  private static String fingerprintSet(List<CompanyMarketObservationV1> observations) {
    return CompanyLifecycleHashV1.fingerprintSetHash(observations);
  }

  private static List<CompanyMarketObservationV1> orderedObservations(
      Iterable<CompanyMarketObservationV1> observations) {
    Map<String, CompanyMarketObservationV1> byMarket =
        new TreeMap<String, CompanyMarketObservationV1>();
    for (CompanyMarketObservationV1 observation : observations) {
      byMarket.put(Objects.requireNonNull(observation, "observation").marketId(), observation);
    }
    return new ArrayList<CompanyMarketObservationV1>(byMarket.values());
  }

  private static List<String> marketIds(List<CompanyMarketObservationV1> observations) {
    List<String> result = new ArrayList<String>();
    for (CompanyMarketObservationV1 observation : observations) {
      result.add(observation.marketId());
    }
    Collections.sort(result);
    return result;
  }

  private static Map<String, CompanyMarketObservationV1> observationsById(
      List<CompanyMarketObservationV1> observations) {
    Map<String, CompanyMarketObservationV1> result =
        new TreeMap<String, CompanyMarketObservationV1>();
    for (CompanyMarketObservationV1 observation : observations) {
      result.put(observation.marketId(), observation);
    }
    return result;
  }

  private static boolean hasReplacementEvidence(List<CompanyMarketObservationV1> observations) {
    for (CompanyMarketObservationV1 observation : observations) {
      if (observation.replacementEvidence()) {
        return true;
      }
    }
    return false;
  }

  private static boolean isRebirthLike(MarketExistence existence) {
    return existence == MarketExistence.TOMBSTONE_CONFIRMED
        || existence == MarketExistence.REBIRTH_CANDIDATE;
  }

  private static boolean hasIdentityMismatch(
      CompanyLifecycleStateV1 before, List<CompanyMarketObservationV1> present) {
    Map<String, CompanyMarketObservationV1> previous =
        observationsById(before.marketObservations());
    for (CompanyMarketObservationV1 observation : present) {
      CompanyMarketObservationV1 prior = previous.get(observation.marketId());
      if (prior == null
          || !prior.marketInstanceId().equals(observation.marketInstanceId())
          || !prior.marketFingerprintHash().equals(observation.marketFingerprintHash())
          || prior.marketGeneration() != observation.marketGeneration()) {
        return true;
      }
    }
    return false;
  }

  private static boolean shouldSplitIndependent(
      List<CompanyMarketObservationV1> group,
      Aggregate aggregate,
      CompanyLifecyclePolicyV1 policy) {
    return policy.independentMarketSplitEnabled()
        && group.size() == 1
        && group.size() >= policy.independentMarketSplitMinMarketCount()
        && aggregate.coverage.compareTo(policy.independentMarketSplitMinCoverage()) >= 0
        && aggregate.economicFlowProxy >= policy.independentMarketSplitMinEconomicFlowProxy()
        && aggregate.assetProxy >= policy.independentMarketSplitMinAssetProxy();
  }

  private Map<String, List<CompanyMarketObservationV1>> groupNewObservations(
      List<CompanyMarketObservationV1> observations) {
    Map<String, List<CompanyMarketObservationV1>> grouped =
        new TreeMap<String, List<CompanyMarketObservationV1>>();
    for (CompanyMarketObservationV1 observation : observations) {
      String faction = observation.ownerFactionId().orElse("unknown");
      String key = faction + "|" + observation.normalizedSector();
      Optional<String> portableId = portableId(faction, observation.normalizedSector());
      if (portableId.isPresent()) {
        key = "catalog|" + portableId.get();
      }
      addObservation(grouped, key, observation);
    }
    return grouped;
  }

  private CompanyLifecycleStateV1 findIdentityMatch(
      Map<String, CompanyLifecycleStateV1> states,
      CompanyAggregationKindV1 kind,
      CompanyMarketObservationV1 observation,
      Optional<String> independentMarketId) {
    Optional<String> observedPortableId =
        kind == CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM
            ? portableId(observation.ownerFactionId().get(), observation.normalizedSector())
            : Optional.<String>empty();
    for (CompanyLifecycleStateV1 state : states.values()) {
      CompanyIdentityV1 identity = state.identity();
      if (observedPortableId.isPresent()
          && !identity.independentMarketId().isPresent()
          && CompanyCatalogAliasV1.portableCompanyId(identity, companyCatalog)
              .filter(observedPortableId.get()::equals)
              .isPresent()) {
        return state;
      }
      boolean compatibleKind =
          kind == CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY
              ? identity.aggregationKind() == CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY
              : isConsortium(identity);
      if (compatibleKind
          && identity.factionId().equalsIgnoreCase(observation.ownerFactionId().get())
          && identity.normalizedSector().equalsIgnoreCase(observation.normalizedSector())
          && identity.independentMarketId().equals(independentMarketId)) {
        return state;
      }
    }
    return null;
  }

  private CompanyIdentityV1 createIdentity(
      CompanyAggregationKindV1 kind,
      CompanyMarketObservationV1 observation,
      Optional<String> independentMarketId) {
    String factionId = observation.ownerFactionId().get();
    CompanyIdentityV1 legacy =
        new CompanyIdentityV1(
            kind,
            factionId,
            observation.normalizedSector(),
            independentMarketId,
            0L,
            displayKey(kind, factionId, observation.normalizedSector(), observation.marketId()));
    if (kind == CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY) {
      return legacy;
    }
    return CompanyCatalogAliasV1.portableIdentity(legacy, companyCatalog).orElse(legacy);
  }

  private Optional<String> portableId(String factionId, String normalizedSector) {
    if (companyCatalog.entries().isEmpty()) {
      return Optional.empty();
    }
    CompanyIdentityV1 legacy =
        new CompanyIdentityV1(
            CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
            factionId,
            normalizedSector,
            Optional.<String>empty(),
            0L,
            displayKey(
                CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM,
                factionId,
                normalizedSector,
                "catalog"));
    return CompanyCatalogAliasV1.portableCompanyId(legacy, companyCatalog);
  }

  private static boolean isConsortium(CompanyIdentityV1 identity) {
    return !identity.independentMarketId().isPresent()
        && (identity.aggregationKind() == CompanyAggregationKindV1.FACTION_SECTOR_CONSORTIUM
            || identity.aggregationKind() == CompanyAggregationKindV1.CATALOG_PORTABLE_COMPANY);
  }

  private static Map<String, String> indexCompanyByMarket(
      Map<String, CompanyLifecycleStateV1> states) {
    Map<String, String> result = new TreeMap<String, String>();
    // SXB-RISK：复合键使共享市场的两家公司保持不同。删除
    // 证据仍然带有市场IDs，因此长期缺失市场行为需要
    // 在将其视为分发安全之前进行多公司集成测试。
    for (CompanyLifecycleStateV1 state : states.values()) {
      for (CompanyMarketObservationV1 observation : state.marketObservations()) {
        result.put(marketInstanceKey(observation), state.identity().companyId());
      }
    }
    return result;
  }

  private static String marketInstanceKey(CompanyMarketObservationV1 observation) {
    return observation.marketId() + "\u0000" + observation.marketInstanceId();
  }

  private static void addObservation(
      Map<String, List<CompanyMarketObservationV1>> target,
      String key,
      CompanyMarketObservationV1 observation) {
    List<CompanyMarketObservationV1> values = target.get(key);
    if (values == null) {
      values = new ArrayList<CompanyMarketObservationV1>();
      target.put(key, values);
    }
    values.add(observation);
  }

  private static boolean hasUnclassified(List<CompanyMarketObservationV1> observations) {
    for (CompanyMarketObservationV1 observation : observations) {
      if (!observation.sectorClassified()) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasNonPublic(List<CompanyMarketObservationV1> observations) {
    for (CompanyMarketObservationV1 observation : observations) {
      if (observation.visibility() != CompanyMarketVisibility.VISIBLE) {
        return true;
      }
    }
    return false;
  }

  private static boolean hasPlayerOwned(List<CompanyMarketObservationV1> observations) {
    for (CompanyMarketObservationV1 observation : observations) {
      if (observation.ownership() == CompanyMarketOwnership.PLAYER) {
        return true;
      }
    }
    return false;
  }

  private static String displayKey(
      CompanyAggregationKindV1 kind, String factionId, String sector, String marketId) {
    if (kind == CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY) {
      return "company.independent." + displayToken(marketId) + "." + displayToken(sector);
    }
    return "company.consortium." + displayToken(factionId) + "." + displayToken(sector);
  }

  private static String displayToken(String value) {
    return value.replaceAll("[^A-Za-z0-9_.-]", "_");
  }

  private static CompanyLifecycleReasonCodeV1 reason(
      CompanyLifecycleStateV1 before,
      CompanyLifecycleStateV1 after,
      boolean ownershipReviewStarted,
      boolean hasUnclassified,
      boolean environmentReset) {
    if (environmentReset) {
      return CompanyLifecycleReasonCodeV1.ENVIRONMENT_RESET;
    }
    if (after.marketExistence() == MarketExistence.TOMBSTONE_CONFIRMED) {
      return CompanyLifecycleReasonCodeV1.MARKET_TOMBSTONE_CONFIRMED;
    }
    if (after.marketExistence() == MarketExistence.REPLACED
        && before.marketExistence() != MarketExistence.REPLACED) {
      return CompanyLifecycleReasonCodeV1.MARKET_REPLACED;
    }
    if (after.marketExistence() == MarketExistence.REBIRTH_CANDIDATE) {
      return CompanyLifecycleReasonCodeV1.MARKET_REBIRTH_CANDIDATE;
    }
    if (after.identity().generation() > before.identity().generation()) {
      return CompanyLifecycleReasonCodeV1.MARKET_REBIRTH_CONFIRMED;
    }
    if (after.ownershipReview() == OwnershipReview.REVIEW && ownershipReviewStarted) {
      return CompanyLifecycleReasonCodeV1.OWNERSHIP_REVIEW_STARTED;
    }
    if (after.ownershipReview() == OwnershipReview.RESOLVED
        && before.ownershipReview() == OwnershipReview.REVIEW) {
      return CompanyLifecycleReasonCodeV1.OWNERSHIP_REVIEW_RESOLVED;
    }
    if (after.instrumentLifecycle() == InstrumentLifecycle.SUSPENDED
        && before.instrumentLifecycle() != InstrumentLifecycle.SUSPENDED) {
      return CompanyLifecycleReasonCodeV1.INSTRUMENT_SUSPENDED;
    }
    if (after.instrumentLifecycle() == InstrumentLifecycle.DELIST_PENDING
        && before.instrumentLifecycle() != InstrumentLifecycle.DELIST_PENDING) {
      return CompanyLifecycleReasonCodeV1.DELIST_REVIEW_STARTED;
    }
    if (after.listed() && !before.listed()) {
      return CompanyLifecycleReasonCodeV1.COMPANY_LISTED;
    }
    if (after.observationQuality() != before.observationQuality() && hasUnclassified) {
      return CompanyLifecycleReasonCodeV1.QUALITY_DEGRADED;
    }
    if (after.historyMaturity() != before.historyMaturity()) {
      return CompanyLifecycleReasonCodeV1.HISTORY_ADVANCED;
    }
    if (!after.policyHash().equals(before.policyHash())) {
      return CompanyLifecycleReasonCodeV1.POLICY_CHANGED;
    }
    return CompanyLifecycleReasonCodeV1.OBSERVATION_UPDATED;
  }

  private static CompanyLifecycleEventV1 event(
      CompanyObservationBatchV1 batch,
      CompanyLifecyclePolicyV1 policy,
      Optional<CompanyLifecycleStateV1> before,
      CompanyLifecycleStateV1 after,
      CompanyLifecycleReasonCodeV1 reason) {
    String eventId =
        CompanyLifecycleHashV1.eventId(batch.idempotencyKey(), after.identity().companyId());
    String eventKey =
        CompanyLifecycleHashV1.eventKey(batch.idempotencyKey(), after.identity().companyId());
    return new CompanyLifecycleEventV1(
        eventId,
        eventKey,
        after.identity().companyId(),
        before,
        after,
        batch.gameDay(),
        batch.sourceObservationHash(),
        reason,
        policy.policyHash());
  }

  private static CompanyLifecycleEventV1 directEvent(
      CompanyLifecycleStateV1 before,
      CompanyLifecycleStateV1 after,
      long gameDay,
      String sourceObservationHash,
      String idempotencyKey,
      String policyHash,
      CompanyLifecycleReasonCodeV1 reason) {
    String eventId = CompanyLifecycleHashV1.eventId(idempotencyKey, after.identity().companyId());
    return new CompanyLifecycleEventV1(
        eventId,
        idempotencyKey,
        after.identity().companyId(),
        Optional.of(before),
        after,
        gameDay,
        sourceObservationHash,
        reason,
        policyHash);
  }

  private static boolean directRequestMatches(
      CompanyLifecycleEventV1 event,
      String companyId,
      long gameDay,
      String sourceObservationHash,
      CompanyLifecyclePolicyV1 policy,
      CompanyLifecycleReasonCodeV1 reasonCode) {
    return event.companyId().equals(companyId)
        && event.gameDay() == gameDay
        && event.sourceObservationHash().equals(sourceObservationHash)
        && event.policyHash().equals(policy.policyHash())
        && event.reasonCode() == reasonCode;
  }

  private void commitDirect(CompanyLifecycleStateV1 after, CompanyLifecycleEventV1 event) {
    Map<String, CompanyLifecycleStateV1> candidateStates =
        new TreeMap<String, CompanyLifecycleStateV1>(states);
    List<CompanyLifecycleEventV1> candidateEvents = new ArrayList<CompanyLifecycleEventV1>(events);
    Map<String, CompanyLifecycleEventV1> candidateEventsByKey =
        new TreeMap<String, CompanyLifecycleEventV1>(eventsByKey);
    candidateStates.put(after.identity().companyId(), after);
    candidateEvents.add(event);
    candidateEventsByKey.put(event.idempotencyKey(), event);
    states = candidateStates;
    events = candidateEvents;
    eventsByKey = candidateEventsByKey;
  }

  private StagedSettlementCandidate requireSettlementCandidate(
      CompanySettlementCandidate candidate) {
    if (!(candidate instanceof InMemoryCompanyLifecycleService.StagedSettlementCandidate)) {
      throw new IllegalArgumentException("unknown company settlement candidate capability");
    }
    StagedSettlementCandidate checked = (StagedSettlementCandidate) candidate;
    if (checked.owner != this) {
      throw new IllegalArgumentException("company settlement candidate belongs to another owner");
    }
    return checked;
  }

  private CompanyLifecycleStateV1 requireState(String companyId) {
    CompanyLifecycleStateV1 state = states.get(companyId);
    if (state == null) {
      throw new IllegalArgumentException("unknown company identity");
    }
    return state;
  }

  private interface StatePredicate {
    boolean matches(CompanyLifecycleStateV1 state);
  }

  private static final class FactionPredicate implements StatePredicate {
    private final String factionId;

    private FactionPredicate(String factionId) {
      this.factionId = factionId;
    }

    @Override
    public boolean matches(CompanyLifecycleStateV1 state) {
      return state.identity().factionId().equals(factionId);
    }
  }

  private static final class SectorPredicate implements StatePredicate {
    private final String normalizedSector;

    private SectorPredicate(String normalizedSector) {
      this.normalizedSector = normalizedSector;
    }

    @Override
    public boolean matches(CompanyLifecycleStateV1 state) {
      return state.identity().normalizedSector().equals(normalizedSector);
    }
  }

  private static final class MarketPredicate implements StatePredicate {
    private final String marketId;

    private MarketPredicate(String marketId) {
      this.marketId = marketId;
    }

    @Override
    public boolean matches(CompanyLifecycleStateV1 state) {
      return state.coveredMarketIds().contains(marketId);
    }
  }

  private static final class Aggregate {
    private final RatePpm coverage;
    private final long economicFlowProxy;
    private final long assetProxy;

    private Aggregate(RatePpm coverage, long economicFlowProxy, long assetProxy) {
      this.coverage = coverage;
      this.economicFlowProxy = economicFlowProxy;
      this.assetProxy = assetProxy;
    }
  }

  private static final class Transition {
    private final CompanyLifecycleStateV1 after;
    private final CompanyLifecycleReasonCodeV1 reasonCode;

    private Transition(CompanyLifecycleStateV1 after, CompanyLifecycleReasonCodeV1 reasonCode) {
      this.after = after;
      this.reasonCode = reasonCode;
    }
  }

  private static final class BatchRecord {
    private final CompanyObservationBatchV1 batch;
    private final String policyHash;
    private final List<CompanyLifecycleEventV1> events;

    private BatchRecord(
        CompanyObservationBatchV1 batch, String policyHash, List<CompanyLifecycleEventV1> events) {
      this.batch = batch;
      this.policyHash = policyHash;
      this.events = Collections.unmodifiableList(new ArrayList<CompanyLifecycleEventV1>(events));
    }

    private CompanyLifecycleBatchRecordV1 asContract() {
      return new CompanyLifecycleBatchRecordV1(batch, policyHash, events);
    }
  }

  /** 一个基于精确生命周期参考的预先构建的最终确定的过渡。 */
  private static final class StagedSettlementCandidate implements CompanySettlementCandidate {
    private final InMemoryCompanyLifecycleService owner;
    private final CompanyLifecycleStateV1 after;
    private final CompanyLifecycleEventV1 event;
    private final Map<String, CompanyLifecycleStateV1> baseStates;
    private final List<CompanyLifecycleEventV1> baseEvents;
    private final Map<String, CompanyLifecycleEventV1> baseEventsByKey;
    private final boolean idempotent;
    private boolean published;

    private StagedSettlementCandidate(
        InMemoryCompanyLifecycleService owner,
        CompanyLifecycleStateV1 after,
        CompanyLifecycleEventV1 event,
        boolean idempotent) {
      this.owner = owner;
      this.after = after;
      this.event = event;
      this.baseStates = owner.states;
      this.baseEvents = owner.events;
      this.baseEventsByKey = owner.eventsByKey;
      this.idempotent = idempotent;
    }
  }
}
