/*
 * 职责：保存单条市场 lane 的已提交状态父链、私有候选和 tick/日状态推进。
 * 边界：多键状态以单引用原子发布；闭市、次日开盘和补偿回滚必须保持跨字段哈希闭合。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitReasonCodeV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentCandidateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentKindV1;
import org.sectorbourse.contracts.execution.fill.FillStagedComponentResultV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStateMutationV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.MutationBarrierV1;

/** 内存中的 staged 市场状态组合单引用发布器。 */
final class InMemoryFillStagedMarketState implements FillStagedMarketStatePort {
  private final MutationBarrierV1 mutationBarrier;
  private final FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition;
  private final Map<String, Candidate> candidates = new HashMap<String, Candidate>();
  private final Map<FillStagedMarketStateMutationV1, Candidate> byMutation =
      new HashMap<FillStagedMarketStateMutationV1, Candidate>();
  private final Map<FillStagedCommitMarketStateV1, FillStagedCommitMarketStateV1> parents =
      new IdentityHashMap<FillStagedCommitMarketStateV1, FillStagedCommitMarketStateV1>();
  private FillStagedCommitMarketStateV1 current;
  private long nextCandidateId = 1L;

  /**
   * 使用一个共享聚合屏障创建适配器。
   *
   * @param initialState 初始市场状态组合
   * @param mutationBarrier 全部聚合 owner 与 reader 共享的屏障
   * @throws NullPointerException 必填参数为 {@code null} 时抛出
   */
  InMemoryFillStagedMarketState(
      FillStagedCommitMarketStateV1 initialState,
      MutationBarrierV1 mutationBarrier,
      FillStagedMarketStatePort.PriceTransitionPortV1 priceTransition) {
    this.current = Objects.requireNonNull(initialState, "initialState");
    this.mutationBarrier = Objects.requireNonNull(mutationBarrier, "mutationBarrier");
    this.priceTransition = Objects.requireNonNull(priceTransition, "priceTransition");
  }

  /** 返回当前已提交市场状态。 */
  @Override
  public FillStagedComponentResultV1 prepare(FillStagedMarketStateMutationV1 mutation) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Objects.requireNonNull(mutation, "mutation");
      Candidate existing = byMutation.get(mutation);
      if (existing != null) {
        if (existing.state == State.PREPARED) {
          return existing.preparedResult;
        }
        if (existing.state == State.COMMITTED) {
          return existing.committedResult;
        }
        byMutation.remove(mutation);
      }
      if (!current.equals(mutation.expected())) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.STALE_COMPONENT);
      }
      FillStagedComponentCandidateV1 handle =
          new FillStagedComponentCandidateV1(
              FillStagedComponentKindV1.MARKET_STATE,
              "market-candidate-" + Long.toHexString(nextCandidateId++));
      FillStagedComponentResultV1 committed = FillStagedComponentResultV1.committed(handle);
      Candidate candidate =
          new Candidate(
              handle,
              mutation,
              FillStagedComponentResultV1.prepared(handle),
              committed,
              FillStagedComponentResultV1.discarded(handle));
      candidates.put(handle.candidateId(), candidate);
      byMutation.put(mutation, candidate);
      return candidate.preparedResult;
    } finally {
      lease.close();
    }
  }

  /** 在已持有屏障时准备一个私有市场候选。 */
  @Override
  public FillStagedComponentResultV1 commit(FillStagedComponentCandidateV1 candidate) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Candidate staged = find(candidate, FillStagedComponentKindV1.MARKET_STATE);
      if (staged == null) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
      }
      if (staged.state == State.COMMITTED) {
        return staged.committedResult;
      }
      if (staged.state == State.DISCARDED) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.STALE_COMPONENT);
      }
      if (!current.equals(staged.mutation.expected())) {
        staged.state = State.DISCARDED;
        byMutation.remove(staged.mutation);
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.STALE_COMPONENT);
      }
      FillStagedCommitMarketStateV1 next = staged.mutation.next();
      parents.put(next, staged.mutation.expected());
      current = next;
      staged.state = State.COMMITTED;
      return staged.committedResult;
    } finally {
      lease.close();
    }
  }

  /** 在已持有屏障时发布一个已准备候选。 */
  @Override
  public FillStagedComponentResultV1 rollback(FillStagedComponentCandidateV1 candidate) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Candidate staged = find(candidate, FillStagedComponentKindV1.MARKET_STATE);
      if (staged == null) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
      }
      if (staged.state == State.DISCARDED) {
        return staged.discardedResult;
      }
      if (staged.state == State.PREPARED) {
        staged.state = State.DISCARDED;
        byMutation.remove(staged.mutation);
        return staged.discardedResult;
      }
      if (staged.state != State.COMMITTED || !current.equals(staged.mutation.next())) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.STALE_COMPONENT);
      }
      FillStagedCommitMarketStateV1 previous = staged.mutation.expected();
      parents.remove(staged.mutation.next());
      current = previous;
      staged.state = State.DISCARDED;
      byMutation.remove(staged.mutation);
      return staged.discardedResult;
    } finally {
      lease.close();
    }
  }

  /** 丢弃一个未发布候选；终止态 tombstone 视为成功。 */
  @Override
  public FillStagedComponentResultV1 discard(FillStagedComponentCandidateV1 candidate) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Candidate staged = find(candidate, FillStagedComponentKindV1.MARKET_STATE);
      if (staged == null) {
        return FillStagedComponentResultV1.rejected(FillStagedCommitReasonCodeV1.INVALID_CONTEXT);
      }
      if (staged.state == State.COMMITTED) {
        return staged.committedResult;
      }
      staged.state = State.DISCARDED;
      byMutation.remove(staged.mutation);
      return staged.discardedResult;
    } finally {
      lease.close();
    }
  }

  /** 回滚一个已发布候选；终止态 tombstone 视为成功。 */
  @Override
  public Optional<FillStagedCommitMarketStateV1> current() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      return Optional.of(current);
    } finally {
      lease.close();
    }
  }

  /** 返回底层共享变更屏障。 */
  @Override
  public boolean containsCommittedState(FillStagedCommitMarketStateV1 state) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (state == null) {
        return false;
      }
      FillStagedCommitMarketStateV1 cursor = current;
      Map<FillStagedCommitMarketStateV1, Boolean> visited =
          new IdentityHashMap<FillStagedCommitMarketStateV1, Boolean>();
      while (cursor != null) {
        if (visited.put(cursor, Boolean.TRUE) != null) {
          return false;
        }
        if (cursor.equals(state)) {
          return true;
        }
        cursor = parents.get(cursor);
      }
      return false;
    } finally {
      lease.close();
    }
  }

  /** 判断给定已提交状态是否存在于当前父链。 */
  @Override
  public MutationBarrierV1 mutationBarrier() {
    return mutationBarrier;
  }

  /**
   * 在成交已提交后发布下一 tick 的纯市场状态。
   *
   * <p>成交关闭其执行 tick 并推进日游标，但 fill snapshot 必须保留在成交 tick。本方法对其后 第一个未处理 tick；若 snapshot
   * 已等于游标，则推进一个尚未处理的市场时钟 tick。
   *
   * @return 已推进或已处于当前 tick 的状态；日终时为空
   */
  Optional<FillStagedCommitMarketStateV1> advanceSnapshotToNextTick() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      FillStagedCommitMarketStateV1 before = current;
      LiquiditySnapshot beforeSnapshot = before.snapshot();
      LiquidityDayState beforeDay = before.dayState();
      long nextTick = Math.addExact(beforeSnapshot.tick(), 1L);
      if (beforeSnapshot.tick() > beforeDay.tickCursor()) {
        throw new IllegalStateException("market snapshot is ahead of its day cursor");
      }
      if (nextTick >= beforeDay.ticksPerDay()) {
        return Optional.empty();
      }

      int nextTickIndex = Math.toIntExact(nextTick);
      long targetCursor = Math.max(beforeDay.tickCursor(), nextTick);
      long nextDayVersion = Math.addExact(beforeDay.stateVersion(), 1L);
      long nextSnapshotVersion = Math.addExact(beforeSnapshot.stateVersion(), 1L);
      FillStagedMarketStatePort.PriceTransitionV1 transition =
          priceTransition.transition(
              beforeSnapshot.instrumentId(),
              beforeSnapshot.generationId(),
              beforeSnapshot.dayId(),
              nextTick,
              beforeSnapshot.cleanMark().raw(),
              beforeSnapshot.tickBudget().units(),
              beforeSnapshot.spreadBps().minorUnits(),
              beforeSnapshot.effectiveSpreadBps().minorUnits());
      Price nextCleanMark = Price.ofRaw(transition.cleanMarkRaw());
      Price nextBid = Price.ofRaw(transition.bidRaw());
      Price nextAsk = Price.ofRaw(transition.askRaw());
      if (nextBid.compareTo(nextCleanMark) > 0 || nextCleanMark.compareTo(nextAsk) > 0) {
        throw new IllegalStateException("market price transition returned inconsistent quotes");
      }
      LiquidityDayState nextDay =
          LiquidityDayState.create(
              beforeDay.schemaVersion(),
              beforeDay.canonicalEncodingVersion(),
              beforeDay.instrumentId(),
              beforeDay.dayId(),
              beforeDay.generationId(),
              beforeDay.liquidityPolicyVersion(),
              beforeDay.liquidityPolicyHash(),
              beforeDay.participantOpenInputId(),
              beforeDay.participantOpenInputHash(),
              beforeDay.baseVolumeAtOpen(),
              beforeDay.ticksPerDay(),
              beforeDay.tickAllocationPolicyVersion(),
              beforeDay.tickAllocationPolicyHash(),
              beforeDay.tickCumulativeBudget(),
              beforeDay.tickBudget(),
              beforeDay.tickAllocationCurveHash(),
              beforeDay.effectivePlayerParticipationPpm(),
              beforeDay.dailyPlayerBudget(),
              beforeDay.dailyPlayerConsumed(),
              beforeDay.tickConsumed(),
              targetCursor,
              beforeDay.lastCommittedFillSeq(),
              nextDayVersion);
      LiquiditySnapshot nextSnapshot =
          LiquiditySnapshot.create(
              beforeSnapshot.schemaVersion(),
              beforeSnapshot.canonicalEncodingVersion(),
              beforeSnapshot.instrumentId(),
              nextTick,
              beforeSnapshot.dayId(),
              beforeSnapshot.generationId(),
              nextCleanMark,
              nextBid,
              nextAsk,
              beforeSnapshot.spreadBps(),
              beforeSnapshot.effectiveSpreadBps(),
              beforeSnapshot.lotSizeUnits(),
              beforeSnapshot.baseVolumeAtOpen(),
              beforeDay.tickBudget().get(nextTickIndex),
              beforeSnapshot.dailyPlayerBudget(),
              beforeSnapshot.dailyPlayerConsumed(),
              beforeSnapshot.permanentImpact(),
              beforeSnapshot.temporaryImpactCapBps(),
              beforeSnapshot.permanentImpactCapBps(),
              beforeSnapshot.inventoryPressureBps(),
              beforeSnapshot.inventoryPressureCapBps(),
              beforeSnapshot.impactStateVersion(),
              beforeSnapshot.impactStateHash(),
              beforeSnapshot.liquidityPolicyVersion(),
              beforeSnapshot.liquidityPolicyHash(),
              beforeSnapshot.marketBaseSnapshotHash(),
              beforeSnapshot.participantOpenInputId(),
              beforeSnapshot.participantOpenInputHash(),
              beforeSnapshot.participantLiquidityInputId(),
              beforeSnapshot.participantLiquidityInputHash(),
              nextSnapshotVersion);
      FillStagedCommitMarketStateV1 next =
          new FillStagedCommitMarketStateV1(
              nextSnapshot,
              nextDay,
              before.impactState(),
              before.instrumentStatus(),
              before.availability(),
              nextCleanMark,
              before.participantContext());
      parents.put(next, before);
      current = next;
      return Optional.of(next);
    } finally {
      lease.close();
    }
  }

  /**
   * 在不改变最后可执行报价或消耗证据的前提下关闭当前日。
   *
   * @return 闭市状态；lane 已闭市时为空
   * @throws IllegalStateException lane 未位于最后可执行 tick 时抛出
   */
  Optional<FillStagedCommitMarketStateV1> closeDay() {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      FillStagedCommitMarketStateV1 before = current;
      LiquiditySnapshot beforeSnapshot = before.snapshot();
      LiquidityDayState beforeDay = before.dayState();
      int ticksPerDay = beforeDay.ticksPerDay();
      if (beforeDay.tickCursor() == ticksPerDay) {
        return Optional.empty();
      }
      int lastTickIndex = Math.toIntExact(ticksPerDay - 1L);
      if (beforeDay.tickCursor() != ticksPerDay - 1L || beforeSnapshot.tick() != lastTickIndex) {
        throw new IllegalStateException("market day cannot close before its last committed tick");
      }
      long nextDayVersion = Math.addExact(beforeDay.stateVersion(), 1L);
      long nextSnapshotVersion = Math.addExact(beforeSnapshot.stateVersion(), 1L);
      LiquidityDayState nextDay =
          beforeDay.withProgress(
              beforeDay.dailyPlayerConsumed(),
              ticksPerDay,
              beforeDay.lastCommittedFillSeq(),
              nextDayVersion);
      LiquiditySnapshot nextSnapshot =
          LiquiditySnapshot.create(
              beforeSnapshot.schemaVersion(),
              beforeSnapshot.canonicalEncodingVersion(),
              beforeSnapshot.instrumentId(),
              beforeSnapshot.tick(),
              beforeSnapshot.dayId(),
              beforeSnapshot.generationId(),
              beforeSnapshot.cleanMark(),
              beforeSnapshot.bid(),
              beforeSnapshot.ask(),
              beforeSnapshot.spreadBps(),
              beforeSnapshot.effectiveSpreadBps(),
              beforeSnapshot.lotSizeUnits(),
              beforeSnapshot.baseVolumeAtOpen(),
              beforeDay.tickBudget().get(lastTickIndex),
              beforeSnapshot.dailyPlayerBudget(),
              beforeSnapshot.dailyPlayerConsumed(),
              beforeSnapshot.permanentImpact(),
              beforeSnapshot.temporaryImpactCapBps(),
              beforeSnapshot.permanentImpactCapBps(),
              beforeSnapshot.inventoryPressureBps(),
              beforeSnapshot.inventoryPressureCapBps(),
              beforeSnapshot.impactStateVersion(),
              beforeSnapshot.impactStateHash(),
              beforeSnapshot.liquidityPolicyVersion(),
              beforeSnapshot.liquidityPolicyHash(),
              beforeSnapshot.marketBaseSnapshotHash(),
              beforeSnapshot.participantOpenInputId(),
              beforeSnapshot.participantOpenInputHash(),
              beforeSnapshot.participantLiquidityInputId(),
              beforeSnapshot.participantLiquidityInputHash(),
              nextSnapshotVersion);
      FillStagedCommitMarketStateV1 next =
          new FillStagedCommitMarketStateV1(
              nextSnapshot,
              nextDay,
              before.impactState(),
              before.instrumentStatus(),
              before.availability(),
              before.executablePrice(),
              before.participantContext());
      parents.put(next, before);
      current = next;
      return Optional.of(next);
    } finally {
      lease.close();
    }
  }

  /**
   * 在持有聚合屏障时回滚一次刚发布的纯市场 tick 推进。
   *
   * <p>这是供 whole-market 协调器使用的包内补偿。调用方必须自行发布匹配的推进，且不得把中间 状态泄露到共享屏障之外。
   *
   * @param advanced {@link #advanceSnapshotToNextTick()} 返回的精确状态
   * @throws IllegalStateException 请求状态不是当前派生状态时抛出
   */
  void rollbackAdvance(FillStagedCommitMarketStateV1 advanced) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      FillStagedCommitMarketStateV1 checked = Objects.requireNonNull(advanced, "advanced");
      FillStagedCommitMarketStateV1 previous = parents.get(checked);
      if (current != checked || previous == null) {
        throw new IllegalStateException("market-only advance rollback target is stale");
      }
      parents.remove(checked);
      current = previous;
    } finally {
      lease.close();
    }
  }

  /**
   * 在持有聚合屏障时回滚一次刚发布的闭市状态。
   *
   * @param closed {@link #closeDay()} 返回的精确状态
   * @throws IllegalStateException 请求状态不是当前派生状态时抛出
   */
  void rollbackDayClose(FillStagedCommitMarketStateV1 closed) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      FillStagedCommitMarketStateV1 checked = Objects.requireNonNull(closed, "closed");
      FillStagedCommitMarketStateV1 previous = parents.get(checked);
      if (current != checked
          || previous == null
          || checked.dayState().dayId() != previous.dayState().dayId()
          || checked.dayState().tickCursor() != checked.dayState().ticksPerDay()
          || previous.dayState().tickCursor() != previous.dayState().ticksPerDay() - 1L) {
        throw new IllegalStateException("day-close rollback target is stale");
      }
      parents.remove(checked);
      current = previous;
    } finally {
      lease.close();
    }
  }

  /**
   * 将一份已验证次日开盘状态追加到已提交父链。
   *
   * @param expectedCurrent 当前精确已提交状态
   * @param nextDay 已验证次日开盘状态
   * @throws IllegalArgumentException 当前 lane 不在预期日边界时抛出
   */
  void appendNextDayState(
      FillStagedCommitMarketStateV1 expectedCurrent, FillStagedCommitMarketStateV1 nextDay) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      FillStagedCommitMarketStateV1 expected =
          Objects.requireNonNull(expectedCurrent, "expectedCurrent");
      FillStagedCommitMarketStateV1 next = Objects.requireNonNull(nextDay, "nextDay");
      if (current != expected
          || !expected.snapshot().instrumentId().equals(next.snapshot().instrumentId())
          || !expected.snapshot().generationId().equals(next.snapshot().generationId())
          || expected.dayState().tickCursor() != expected.dayState().ticksPerDay()
          || expected.snapshot().tick() != expected.dayState().ticksPerDay() - 1L
          || next.snapshot().dayId() != Math.addExact(expected.snapshot().dayId(), 1L)
          || next.snapshot().tick() != 0L
          || next.dayState().tickCursor() != 0L
          || next.dayState().dailyPlayerConsumed().units() != 0L
          || next.snapshot().dailyPlayerConsumed().units() != 0L) {
        throw new IllegalArgumentException(
            "next-day opening state does not follow the current lane");
      }
      for (org.sectorbourse.contracts.market.Quantity consumed : next.dayState().tickConsumed()) {
        if (consumed.units() != 0L) {
          throw new IllegalArgumentException("next-day opening consumption must be empty");
        }
      }
      parents.put(next, expected);
      current = next;
    } finally {
      lease.close();
    }
  }

  /**
   * 在持有聚合屏障时回滚一次刚发布的次日开盘状态。
   *
   * @param opened 发布路径返回的精确开盘状态
   * @throws IllegalStateException 请求状态不是当前派生状态时抛出
   */
  void rollbackNextDay(FillStagedCommitMarketStateV1 opened) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      FillStagedCommitMarketStateV1 checked = Objects.requireNonNull(opened, "opened");
      FillStagedCommitMarketStateV1 previous = parents.get(checked);
      if (current != checked
          || previous == null
          || checked.snapshot().dayId() != previous.snapshot().dayId() + 1L) {
        throw new IllegalStateException("next-day opening rollback target is stale");
      }
      parents.remove(checked);
      current = previous;
    } finally {
      lease.close();
    }
  }

  /** 捕获从初始到当前的完整已提交市场父链。 */
  List<FillStagedCommitMarketStateV1> captureHistory() {
    return captureHistory(Integer.MAX_VALUE);
  }

  /** 捕获从链尾开始最多 {@code maximum} 个状态的稳定升序窗口。 */
  List<FillStagedCommitMarketStateV1> captureHistory(int maximum) {
    if (maximum < 1) {
      throw new IllegalArgumentException("maximum must be positive");
    }
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      if (hasPreparedCandidate()) {
        throw new IllegalStateException("fill market has a prepared candidate");
      }
      List<FillStagedCommitMarketStateV1> history =
          new ArrayList<FillStagedCommitMarketStateV1>(Math.min(maximum, 1_024));
      Map<FillStagedCommitMarketStateV1, Boolean> visited =
          new IdentityHashMap<FillStagedCommitMarketStateV1, Boolean>();
      FillStagedCommitMarketStateV1 cursor = current;
      while (cursor != null && history.size() < maximum) {
        if (visited.put(cursor, Boolean.TRUE) != null) {
          throw new IllegalStateException("fill market parent chain contains a cycle");
        }
        history.add(cursor);
        cursor = parents.get(cursor);
      }
      Collections.reverse(history);
      return Collections.unmodifiableList(history);
    } finally {
      lease.close();
    }
  }

  /** 将一份已预校验的已提交父链安装到空 owner。 */
  void restoreHistory(List<FillStagedCommitMarketStateV1> history) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      Objects.requireNonNull(history, "history");
      if (history.isEmpty() || hasPreparedCandidate()) {
        throw new IllegalArgumentException("fill market history is invalid");
      }
      candidates.clear();
      byMutation.clear();
      parents.clear();
      for (FillStagedCommitMarketStateV1 state : history) {
        Objects.requireNonNull(state, "marketState");
      }
      for (int index = 1; index < history.size(); index++) {
        parents.put(history.get(index), history.get(index - 1));
      }
      current = history.get(history.size() - 1);
    } finally {
      lease.close();
    }
  }

  /** 仅用于进程内聚焦测试设置替换已提交状态。 */
  void replaceForTest(FillStagedCommitMarketStateV1 state) {
    MutationBarrierV1.Lease lease = mutationBarrier.acquire();
    try {
      FillStagedCommitMarketStateV1 next = Objects.requireNonNull(state, "state");
      if (!current.equals(next)) {
        parents.put(next, current);
        current = next;
      }
    } finally {
      lease.close();
    }
  }

  private Candidate find(
      FillStagedComponentCandidateV1 candidate, FillStagedComponentKindV1 expectedKind) {
    if (candidate == null || candidate.kind() != expectedKind) {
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

  private enum State {
    PREPARED,
    COMMITTED,
    DISCARDED
  }

  private static final class Candidate {
    private final FillStagedComponentCandidateV1 handle;
    private final FillStagedMarketStateMutationV1 mutation;
    private final FillStagedComponentResultV1 preparedResult;
    private final FillStagedComponentResultV1 committedResult;
    private final FillStagedComponentResultV1 discardedResult;
    private State state;

    private Candidate(
        FillStagedComponentCandidateV1 handle,
        FillStagedMarketStateMutationV1 mutation,
        FillStagedComponentResultV1 preparedResult,
        FillStagedComponentResultV1 committedResult,
        FillStagedComponentResultV1 discardedResult) {
      this.handle = handle;
      this.mutation = mutation;
      this.preparedResult = preparedResult;
      this.committedResult = committedResult;
      this.discardedResult = discardedResult;
      this.state = State.PREPARED;
    }
  }
}
