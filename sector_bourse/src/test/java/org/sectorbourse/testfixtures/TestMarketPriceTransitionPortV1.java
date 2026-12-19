/*
 * 职责：为纯 Java 运行时与快照测试提供独立市场 tick 价格转移 oracle。
 * 边界：只存在于测试源码，不进入生产 JAR，也不读取游戏、原生库或存档。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.testfixtures;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.market.FixedPointMath;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;

/** 测试专用的确定性价格与双边报价独立实现。 */
public final class TestMarketPriceTransitionPortV1
    implements FillStagedMarketStatePort.PriceTransitionPortV1 {
  private static final BigInteger RATIO_DENOMINATOR = BigInteger.valueOf(RatePpm.RATIO_DENOMINATOR);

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

  @Override
  public Optional<Map<String, FillStagedCommitMarketStateV1>> advanceAllSnapshotsToNextTick(
      Map<String, FillStagedCommitMarketStateV1> current) {
    validateSynchronizedLanes(current, false);
    TreeMap<String, FillStagedCommitMarketStateV1> advanced =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : current.entrySet()) {
      Optional<FillStagedCommitMarketStateV1> next = advanceSnapshotToNextTick(entry.getValue());
      if (!next.isPresent()) {
        return Optional.empty();
      }
      advanced.put(entry.getKey(), next.get());
    }
    validateSynchronizedLanes(advanced, false);
    return Optional.of(Collections.unmodifiableMap(advanced));
  }

  @Override
  public Optional<Map<String, FillStagedCommitMarketStateV1>> closeAllSnapshotsToDayEnd(
      Map<String, FillStagedCommitMarketStateV1> current) {
    validateSynchronizedLanes(current, true);
    FillStagedCommitMarketStateV1 baseline = current.values().iterator().next();
    if (baseline.dayState().tickCursor() == baseline.dayState().ticksPerDay()) {
      return Optional.empty();
    }
    TreeMap<String, FillStagedCommitMarketStateV1> closed =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : current.entrySet()) {
      Optional<FillStagedCommitMarketStateV1> next = closeDay(entry.getValue());
      if (!next.isPresent()) {
        throw new IllegalStateException("market lane did not publish a day close");
      }
      closed.put(entry.getKey(), next.get());
    }
    validateSynchronizedLanes(closed, true);
    return Optional.of(Collections.unmodifiableMap(closed));
  }

  @Override
  public Map<String, FillStagedCommitMarketStateV1> applyNextDayOpen(
      Map<String, FillStagedCommitMarketStateV1> current, MarketDayOpenBundleV1 bundle) {
    validateSynchronizedLanes(current, false);
    if (!new ArrayList<String>(current.keySet()).equals(bundle.instrumentIds())) {
      throw new IllegalArgumentException("day-open bundle lane set differs from portfolio");
    }
    FillStagedCommitMarketStateV1 baseline = current.values().iterator().next();
    for (FillStagedCommitMarketStateV1 state : current.values()) {
      if (state.dayState().tickCursor() != state.dayState().ticksPerDay()
          || state.snapshot().tick() != state.dayState().ticksPerDay() - 1L) {
        throw new IllegalStateException("portfolio lanes are not at a complete day end");
      }
    }
    long expectedDay = Math.addExact(baseline.snapshot().dayId(), 1L);
    if (bundle.dayId() != expectedDay) {
      throw new IllegalArgumentException("day-open bundle is not the next market day");
    }
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : bundle.markets().entrySet()) {
      FillStagedCommitMarketStateV1 before = current.get(entry.getKey());
      FillStagedCommitMarketStateV1 next = entry.getValue();
      if (before == null
          || !before.snapshot().generationId().equals(next.snapshot().generationId())
          || !before.snapshot().instrumentId().equals(next.snapshot().instrumentId())
          || before.dayState().ticksPerDay() != next.dayState().ticksPerDay()) {
        throw new IllegalArgumentException("day-open bundle lane identity differs from runtime");
      }
    }
    TreeMap<String, FillStagedCommitMarketStateV1> opened =
        new TreeMap<String, FillStagedCommitMarketStateV1>();
    for (String instrumentId : current.keySet()) {
      opened.put(instrumentId, bundle.markets().get(instrumentId));
    }
    return Collections.unmodifiableMap(opened);
  }

  private static void validateSynchronizedLanes(
      Map<String, FillStagedCommitMarketStateV1> lanes, boolean requireSharedCursor) {
    if (lanes == null || lanes.isEmpty()) {
      throw new IllegalStateException("market lane set must not be empty");
    }
    FillStagedCommitMarketStateV1 baseline = null;
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : lanes.entrySet()) {
      FillStagedCommitMarketStateV1 current = entry.getValue();
      if (!entry.getKey().equals(current.snapshot().instrumentId())) {
        throw new IllegalStateException("market lane key differs from state instrument");
      }
      if (baseline == null) {
        baseline = current;
        continue;
      }
      if (!baseline.snapshot().generationId().equals(current.snapshot().generationId())
          || baseline.snapshot().dayId() != current.snapshot().dayId()
          || baseline.snapshot().tick() != current.snapshot().tick()
          || baseline.dayState().ticksPerDay() != current.dayState().ticksPerDay()
          || (requireSharedCursor
              && baseline.dayState().tickCursor() != current.dayState().tickCursor())) {
        throw new IllegalStateException("multi-lane market clocks diverged");
      }
    }
  }

  @Override
  public ImpactState transitionImpact(
      FillImpactTransitionPolicyV1 policy,
      ImpactState beforeState,
      OrderSide side,
      Quantity fillQuantity,
      Quantity baseVolumeAtOpen,
      String participantInputHash,
      String fillId,
      long tick,
      long fillSequence,
      RateBps realizedPermanentImpact,
      long nextStateVersion) {
    String checkedParticipantHash =
        org.sectorbourse.contracts.execution.fill.FillContractText.requireSha256(
            participantInputHash, "participantInputHash");
    String checkedFillId =
        org.sectorbourse.contracts.execution.fill.FillContractText.requireIdentifier(
            fillId, "fillId", 128);
    if (fillQuantity.units() <= 0L || baseVolumeAtOpen.units() <= 0L) {
      throw new IllegalArgumentException("fill quantity and base volume must be positive");
    }
    if (realizedPermanentImpact.minorUnits() < 0L) {
      throw new IllegalArgumentException("realizedPermanentImpact must be non-negative");
    }
    if (!policy.mathAlgorithmVersion().equals(beforeState.mathAlgorithmVersion())) {
      throw new IllegalArgumentException("mathAlgorithmVersion must match the before state");
    }
    if (tick < 0L || fillSequence < 0L || nextStateVersion < 0L) {
      throw new IllegalArgumentException("impact transition counters must be non-negative");
    }
    if (tick < beforeState.lastDecayTick()) {
      throw new IllegalArgumentException("impact transition tick must not precede the decay tick");
    }

    long pressureCap = beforeState.inventoryPressureCapBps().minorUnits();
    long clampedTarget =
        clamp(policy.regimePressureTargetBps().minorUnits(), -pressureCap, pressureCap);
    long meanReversionRaw =
        FixedPointMath.mulDivHalfAway(
            Math.subtractExact(clampedTarget, beforeState.inventoryPressureBps().minorUnits()),
            Math.subtractExact(RatePpm.RATIO_DENOMINATOR, policy.pressureRetentionPpm().ppm()),
            RatePpm.RATIO_DENOMINATOR);
    long signedFillUnits =
        side == OrderSide.BUY ? fillQuantity.units() : Math.negateExact(fillQuantity.units());
    long playerPressureRaw =
        playerPressureRaw(
            policy.pressurePerTurnoverBps().minorUnits(),
            signedFillUnits,
            baseVolumeAtOpen.units(),
            beforeState.inventoryPressureBps().minorUnits(),
            policy.mathAlgorithmVersion());
    playerPressureRaw =
        clamp(
            playerPressureRaw,
            -policy.playerPressureCapBps().minorUnits(),
            policy.playerPressureCapBps().minorUnits());
    long afterPressureRaw =
        clamp(
            Math.addExact(
                Math.addExact(beforeState.inventoryPressureBps().minorUnits(), meanReversionRaw),
                playerPressureRaw),
            -beforeState.inventoryPressureCapBps().minorUnits(),
            beforeState.inventoryPressureCapBps().minorUnits());
    long signedPermanentDelta =
        Math.multiplyExact(side == OrderSide.BUY ? 1L : -1L, realizedPermanentImpact.minorUnits());
    long afterPermanentRaw =
        Math.addExact(beforeState.permanentImpact().minorUnits(), signedPermanentDelta);

    return ImpactState.create(
        beforeState.schemaVersion(),
        beforeState.canonicalEncodingVersion(),
        beforeState.instrumentId(),
        RateBps.ofMinorUnits(afterPermanentRaw),
        beforeState.permanentImpactCapBps(),
        RateBps.ofMinorUnits(afterPressureRaw),
        beforeState.inventoryPressureCapBps(),
        Optional.of(checkedParticipantHash),
        Optional.of(checkedFillId),
        tick,
        fillSequence,
        policy.mathAlgorithmVersion(),
        nextStateVersion);
  }

  @Override
  public FillStagedCommitMarketStateV1 transitionFillState(
      FillStagedCommitMarketStateV1 before,
      long beforeBudgetTick,
      Quantity afterTickConsumed,
      Quantity afterDayConsumed,
      long fillSequence,
      ImpactState afterImpactState) {
    LiquiditySnapshot beforeSnapshot = before.snapshot();
    LiquidityDayState beforeDay = before.dayState();
    if (beforeBudgetTick < 0L
        || beforeBudgetTick >= beforeDay.ticksPerDay()
        || beforeBudgetTick > Integer.MAX_VALUE) {
      throw new IllegalArgumentException("fill tick is outside the market day");
    }
    int tickIndex = (int) beforeBudgetTick;
    List<Quantity> consumed = new ArrayList<Quantity>(beforeDay.tickConsumed());
    consumed.set(tickIndex, afterTickConsumed);
    long nextCursor = Math.max(beforeDay.tickCursor(), Math.addExact(beforeBudgetTick, 1L));
    long nextDayVersion = Math.addExact(beforeDay.stateVersion(), 1L);
    long nextSnapshotVersion = Math.addExact(beforeSnapshot.stateVersion(), 1L);
    LiquidityDayState nextDay =
        beforeDay.withProgress(
            afterDayConsumed, consumed, nextCursor, fillSequence, nextDayVersion);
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
            beforeSnapshot.tickBudget(),
            beforeSnapshot.dailyPlayerBudget(),
            afterDayConsumed,
            afterImpactState.permanentImpact(),
            beforeSnapshot.temporaryImpactCapBps(),
            afterImpactState.permanentImpactCapBps(),
            afterImpactState.inventoryPressureBps(),
            afterImpactState.inventoryPressureCapBps(),
            afterImpactState.stateVersion(),
            afterImpactState.impactStateHash(),
            beforeSnapshot.liquidityPolicyVersion(),
            beforeSnapshot.liquidityPolicyHash(),
            beforeSnapshot.marketBaseSnapshotHash(),
            beforeSnapshot.participantOpenInputId(),
            beforeSnapshot.participantOpenInputHash(),
            beforeSnapshot.participantLiquidityInputId(),
            beforeSnapshot.participantLiquidityInputHash(),
            nextSnapshotVersion);
    return new FillStagedCommitMarketStateV1(
        nextSnapshot,
        nextDay,
        afterImpactState,
        before.instrumentStatus(),
        before.availability(),
        before.executablePrice(),
        before.participantContext());
  }

  private static long clamp(long value, long minimum, long maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }

  private static long playerPressureRaw(
      long amplitudeBps,
      long signedFillUnits,
      long baseVolumeUnits,
      long currentPressureBps,
      String mathAlgorithmVersion) {
    if (!FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION.equals(mathAlgorithmVersion)) {
      return FixedPointMath.mulDivHalfAway(amplitudeBps, signedFillUnits, baseVolumeUnits);
    }
    long amplitude = Math.max(1L, amplitudeBps);
    long boundedCurrent = Math.max(-amplitude + 1L, Math.min(amplitude - 1L, currentPressureBps));
    BigInteger currentRatioPpm =
        BigInteger.valueOf(boundedCurrent)
            .multiply(RATIO_DENOMINATOR)
            .divide(BigInteger.valueOf(amplitude - Math.abs(boundedCurrent)));
    BigInteger fillRatioPpm =
        BigInteger.valueOf(signedFillUnits)
            .multiply(RATIO_DENOMINATOR)
            .divide(BigInteger.valueOf(baseVolumeUnits));
    BigInteger nextRatioPpm = currentRatioPpm.add(fillRatioPpm);
    BigInteger denominator = RATIO_DENOMINATOR.add(nextRatioPpm.abs());
    BigInteger magnitude =
        BigInteger.valueOf(amplitude)
            .multiply(nextRatioPpm.abs())
            .add(denominator.shiftRight(1))
            .divide(denominator)
            .min(BigInteger.valueOf(amplitude));
    long nextPressure =
        nextRatioPpm.signum() < 0
            ? Math.negateExact(magnitude.longValueExact())
            : magnitude.longValueExact();
    return Math.subtractExact(nextPressure, currentPressureBps);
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
