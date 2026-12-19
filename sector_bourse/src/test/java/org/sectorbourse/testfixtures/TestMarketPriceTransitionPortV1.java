/*
 * 职责：为纯 Java 运行时与快照测试提供独立市场 tick 价格转移 oracle。
 * 边界：只存在于测试源码，不进入生产 JAR，也不读取游戏、原生库或存档。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.testfixtures;

import java.util.Optional;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;

/** 测试专用的确定性价格与双边报价独立实现。 */
public final class TestMarketPriceTransitionPortV1
    implements FillStagedMarketStatePort.PriceTransitionPortV1 {
  /** 无状态测试单例。 */
  public static final TestMarketPriceTransitionPortV1 INSTANCE =
      new TestMarketPriceTransitionPortV1();

  private TestMarketPriceTransitionPortV1() {}

  @Override
  public FillStagedMarketStatePort.PriceTransitionV1 transition(
      String instrumentId,
      String generationId,
      long dayId,
      long nextTick,
      long currentCleanMarkRaw,
      long tickBudgetUnits,
      long spreadBps,
      long effectiveSpreadBps) {
    long signal = stableSignal(instrumentId, generationId, dayId, nextTick);
    long movementBps = 1L + ((signal >>> 32) & 0x7fffffffL) % 7L;
    movementBps += Math.min(4L, Math.max(0L, tickBudgetUnits / 1_000L));
    movementBps = Math.min(12L, movementBps);
    long delta = Math.max(1L, scaledByBasisPoints(currentCleanMarkRaw, movementBps));
    boolean upward = (signal & 1L) == 0L;
    if (currentCleanMarkRaw == 1L) {
      upward = true;
    } else if (currentCleanMarkRaw == 1_000_000_000_000L) {
      upward = false;
    }
    long nextRaw =
        upward
            ? Math.min(1_000_000_000_000L, currentCleanMarkRaw + delta)
            : Math.max(1L, currentCleanMarkRaw - delta);
    if (nextRaw == currentCleanMarkRaw && currentCleanMarkRaw < 1_000_000_000_000L) {
      nextRaw = currentCleanMarkRaw + 1L;
    }
    long halfSpread = halfSpreadRaw(nextRaw, Math.max(spreadBps, effectiveSpreadBps));
    long bidRaw = Math.max(1L, nextRaw - halfSpread);
    long askRaw = Math.min(1_000_000_000_000L, Math.max(bidRaw, nextRaw + halfSpread));
    return new FillStagedMarketStatePort.PriceTransitionV1(nextRaw, bidRaw, askRaw);
  }

  @Override
  public Optional<FillStagedCommitMarketStateV1> advanceSnapshotToNextTick(
      FillStagedCommitMarketStateV1 before) {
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
        transition(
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
        beforeDay.withProgress(
            beforeDay.dailyPlayerConsumed(),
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
    return Optional.of(
        new FillStagedCommitMarketStateV1(
            nextSnapshot,
            nextDay,
            before.impactState(),
            before.instrumentStatus(),
            before.availability(),
            nextCleanMark,
            before.participantContext()));
  }

  @Override
  public Optional<FillStagedCommitMarketStateV1> closeDay(FillStagedCommitMarketStateV1 before) {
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
    return Optional.of(
        new FillStagedCommitMarketStateV1(
            nextSnapshot,
            nextDay,
            before.impactState(),
            before.instrumentStatus(),
            before.availability(),
            before.executablePrice(),
            before.participantContext()));
  }

  private static long halfSpreadRaw(long markRaw, long spreadBps) {
    long boundedSpreadBps = Math.min(Math.max(0L, spreadBps), 20_000L);
    long whole = Math.multiplyExact(markRaw / 20_000L, boundedSpreadBps);
    long remainder = markRaw % 20_000L;
    long partial =
        Math.addExact(Math.multiplyExact(remainder, boundedSpreadBps), 19_999L) / 20_000L;
    return Math.max(1L, Math.addExact(whole, partial));
  }

  private static long scaledByBasisPoints(long raw, long basisPoints) {
    long whole = Math.multiplyExact(raw / 10_000L, basisPoints);
    long remainder = raw % 10_000L;
    long partial = (Math.multiplyExact(remainder, basisPoints) + 9_999L) / 10_000L;
    return Math.addExact(whole, partial);
  }

  private static long stableSignal(
      String instrumentId, String generationId, long dayId, long tick) {
    long hash = 0xcbf29ce484222325L;
    hash = mixStableSignal(hash, instrumentId);
    hash = mixStableSignal(hash, generationId);
    hash = mixStableSignal(hash, Long.toString(dayId));
    hash = mixStableSignal(hash, Long.toString(tick));
    hash ^= dayId + 0x9e3779b97f4a7c15L;
    hash *= 0x100000001b3L;
    hash ^= tick + 0x9e3779b97f4a7c15L;
    return mix64(hash);
  }

  private static long mixStableSignal(long seed, String value) {
    long hash = seed;
    for (int index = 0; index < value.length(); index++) {
      char character = value.charAt(index);
      hash ^= character & 0xffL;
      hash *= 0x100000001b3L;
      hash ^= (character >>> 8) & 0xffL;
      hash *= 0x100000001b3L;
    }
    return hash;
  }

  private static long mix64(long value) {
    long mixed = value;
    mixed = (mixed ^ (mixed >>> 30)) * 0xbf58476d1ce4e5b9L;
    mixed = (mixed ^ (mixed >>> 27)) * 0x94d049bb133111ebL;
    return mixed ^ (mixed >>> 31);
  }
}
