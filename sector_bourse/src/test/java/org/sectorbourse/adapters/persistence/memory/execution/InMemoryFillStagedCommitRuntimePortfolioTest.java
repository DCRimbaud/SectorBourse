/*
 * 测试职责：验证多 lane fill portfolio 的共享屏障、同步推进与 all-or-none 发布。
 * 关键覆盖：tick 推进、闭市、次日开盘、lane 分歧、逆序补偿与 identity 唯一性。
 * 失败不变量：任一 lane 失败时不得留下可见部分发布；补偿失败必须显式抛出。
 * 边界：进程内内存夹具，不覆盖 Save 恢复或真实进程终止。
 * 最近修改：2026-12-05。
 */
package org.sectorbourse.adapters.persistence.memory.execution;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.sectorbourse.bootstrap.runtime.CoreSessionBootstrapSpecV1;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;
import org.sectorbourse.bootstrap.runtime.CoreSessionRuntimeBootstrapFactory;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3AuthorityV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.contracts.runtime.RuntimeFillPortfolioSnapshotV1;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryLedgerStaging;
import org.sectorbourse.modules.accounting.InMemoryPositionLotStore;
import org.sectorbourse.testfixtures.TestLedgerSnapshotDigestPortV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;
import org.sectorbourse.testfixtures.TestRuntimeCompositionIdentityPortV1;

/** 保护共享多 lane fill runtime 容器。 */
class InMemoryFillStagedCommitRuntimePortfolioTest {
  @Test
  void createsSortedSharedLanesAndRestoresTheCompletePortfolio() {
    Map<String, FillStagedCommitMarketStateV1> markets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    markets.put("equity:b", initialMarket("equity:b", 100L));
    markets.put("equity:a", initialMarket("equity:a", 100L));
    MarketRuntimeConfigurationV1 configuration = configuration(true, 2, "equity:a");
    Shared shared = new Shared();

    InMemoryFillStagedCommitRuntimePortfolio portfolio =
        new InMemoryFillStagedCommitRuntimePortfolio(
            shared.staging,
            markets,
            shared.barrier,
            null,
            impactPolicy(),
            shared.positions,
            shared.authority,
            configuration,
            TestMarketPriceTransitionPortV1.INSTANCE);
    RuntimeFillPortfolioSnapshotV1 snapshot = portfolio.captureSnapshot();

    assertEquals(java.util.Arrays.asList("equity:a", "equity:b"), portfolio.instrumentIds());
    assertEquals(configuration, portfolio.configuration());
    assertEquals("equity:a", portfolio.currentMarketState().get().snapshot().instrumentId());
    assertEquals(
        "equity:b", portfolio.currentMarketState("equity:b").get().snapshot().instrumentId());
    throwsUnsupportedAdvance(portfolio);
    assertTrue(portfolio.advanceAllSnapshotsToNextTick().isPresent());
    assertEquals(1L, portfolio.currentMarketState("equity:a").get().snapshot().tick());
    assertEquals(1L, portfolio.currentMarketState("equity:b").get().snapshot().tick());

    Shared restoredShared = new Shared();
    InMemoryFillStagedCommitRuntimePortfolio restored =
        InMemoryFillStagedCommitRuntimePortfolio.restoreSnapshot(
            restoredShared.staging,
            snapshot,
            restoredShared.barrier,
            restoredShared.positions,
            restoredShared.authority,
            configuration,
            TestMarketPriceTransitionPortV1.INSTANCE);
    assertEquals(snapshot, restored.captureSnapshot());
  }

  @Test
  void rejectsDisabledMultiMarketCountOverflowAndClockMismatch() {
    Map<String, FillStagedCommitMarketStateV1> twoLanes =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    twoLanes.put("equity:a", initialMarket("equity:a", 100L));
    twoLanes.put("equity:b", initialMarket("equity:b", 100L));
    Shared shared = new Shared();

    assertThrows(
        IllegalArgumentException.class,
        () ->
            new InMemoryFillStagedCommitRuntimePortfolio(
                shared.staging,
                twoLanes,
                shared.barrier,
                null,
                impactPolicy(),
                shared.positions,
                shared.authority,
                configuration(false, 2, "equity:a")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new InMemoryFillStagedCommitRuntimePortfolio(
                shared.staging,
                twoLanes,
                shared.barrier,
                null,
                impactPolicy(),
                shared.positions,
                shared.authority,
                configuration(true, 1, "equity:a")));

    Map<String, FillStagedCommitMarketStateV1> mismatchedClock =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    mismatchedClock.put("equity:a", initialMarket("equity:a", 100L));
    mismatchedClock.put("equity:b", initialMarket("equity:b", 101L));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            new InMemoryFillStagedCommitRuntimePortfolio(
                shared.staging,
                mismatchedClock,
                shared.barrier,
                null,
                impactPolicy(),
                shared.positions,
                shared.authority,
                configuration(true, 2, "equity:a")));
  }

  @Test
  void advancesSynchronizedLanesAndCatchesUpDifferingCursors() {
    Map<String, FillStagedCommitMarketStateV1> markets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    markets.put("equity:a", marketWithCursor("equity:a", 100L, 2L));
    markets.put("equity:b", marketWithCursor("equity:b", 100L, 2L));
    Shared shared = new Shared();
    InMemoryFillStagedCommitRuntimePortfolio portfolio =
        new InMemoryFillStagedCommitRuntimePortfolio(
            shared.staging,
            markets,
            shared.barrier,
            null,
            impactPolicy(),
            shared.positions,
            shared.authority,
            configuration(true, 2, "equity:a"),
            TestMarketPriceTransitionPortV1.INSTANCE);

    java.util.Optional<Map<String, FillStagedCommitMarketStateV1>> advanced =
        portfolio.advanceAllSnapshotsToNextTick();
    assertTrue(advanced.isPresent());
    assertEquals(1L, advanced.get().get("equity:a").snapshot().tick());
    assertEquals(1L, advanced.get().get("equity:b").snapshot().tick());
    assertEquals(1L, portfolio.currentMarketState("equity:a").get().snapshot().tick());
    assertEquals(1L, portfolio.currentMarketState("equity:b").get().snapshot().tick());
    assertEquals(2, portfolio.captureSnapshot().markets().get("equity:a").marketHistory().size());

    Map<String, FillStagedCommitMarketStateV1> gap =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    gap.put("equity:a", marketWithCursor("equity:a", 100L, 2L));
    gap.put("equity:b", marketWithCursor("equity:b", 100L, 1L));
    Shared gappedShared = new Shared();
    InMemoryFillStagedCommitRuntimePortfolio gapped =
        new InMemoryFillStagedCommitRuntimePortfolio(
            gappedShared.staging,
            gap,
            gappedShared.barrier,
            null,
            impactPolicy(),
            gappedShared.positions,
            gappedShared.authority,
            configuration(true, 2, "equity:a"),
            TestMarketPriceTransitionPortV1.INSTANCE);
    assertTrue(gapped.advanceAllSnapshotsToNextTick().isPresent());
    assertTrue(gapped.advanceAllSnapshotsToNextTick().isPresent());
    assertEquals(2L, gapped.currentMarketState("equity:a").get().snapshot().tick());
    assertEquals(2L, gapped.currentMarketState("equity:b").get().snapshot().tick());
  }

  @Test
  void opensAllLanesOntoTheNextDayAndRejectsIncompleteOrMismatchedInputs() {
    Shared shared = new Shared();
    InMemoryFillStagedCommitRuntimePortfolio portfolio =
        new InMemoryFillStagedCommitRuntimePortfolio(
            shared.staging,
            dayEndLanes(),
            shared.barrier,
            null,
            impactPolicy(),
            shared.positions,
            shared.authority,
            configuration(true, 2, "equity:a"),
            TestMarketPriceTransitionPortV1.INSTANCE);
    MarketDayOpenBundleV1 bundle = nextDayBundle(101L);

    Map<String, FillStagedCommitMarketStateV1> opened = portfolio.applyNextDayOpen(bundle);
    assertEquals(101L, opened.get("equity:a").snapshot().dayId());
    assertEquals(0L, portfolio.currentMarketState("equity:b").get().snapshot().tick());
    assertEquals(
        101L,
        portfolio
            .captureSnapshot()
            .markets()
            .get("equity:a")
            .marketHistory()
            .get(1)
            .snapshot()
            .dayId());

    Shared incompleteShared = new Shared();
    InMemoryFillStagedCommitRuntimePortfolio incomplete =
        new InMemoryFillStagedCommitRuntimePortfolio(
            incompleteShared.staging,
            notDayEndLanes(),
            incompleteShared.barrier,
            null,
            impactPolicy(),
            incompleteShared.positions,
            incompleteShared.authority,
            configuration(true, 2, "equity:a"));
    assertThrows(IllegalStateException.class, () -> incomplete.applyNextDayOpen(bundle));

    Map<String, FillStagedCommitMarketStateV1> oneLane =
        java.util.Collections.singletonMap("equity:a", nextDayMarket("equity:a", 101L));
    assertThrows(
        IllegalArgumentException.class,
        () -> portfolio.applyNextDayOpen(new MarketDayOpenBundleV1(101L, oneLane)));
  }

  @Test
  void closesAllSynchronizedLanesWithoutChangingTheirLastQuote() {
    Shared shared = new Shared();
    InMemoryFillStagedCommitRuntimePortfolio portfolio =
        new InMemoryFillStagedCommitRuntimePortfolio(
            shared.staging,
            notDayEndLanes(),
            shared.barrier,
            null,
            impactPolicy(),
            shared.positions,
            shared.authority,
            configuration(true, 2, "equity:a"),
            TestMarketPriceTransitionPortV1.INSTANCE);
    for (int index = 1; index < 8; index++) {
      assertTrue(portfolio.advanceAllSnapshotsToNextTick().isPresent());
    }
    FillStagedCommitMarketStateV1 before = portfolio.currentMarketState("equity:a").get();

    Map<String, FillStagedCommitMarketStateV1> closed = portfolio.closeAllSnapshotsToDayEnd().get();

    assertEquals(8L, closed.get("equity:a").dayState().tickCursor());
    assertEquals(before.snapshot().tick(), closed.get("equity:a").snapshot().tick());
    assertEquals(before.snapshot().bid(), closed.get("equity:a").snapshot().bid());
    assertEquals(before.snapshot().ask(), closed.get("equity:a").snapshot().ask());
    assertEquals(8L, portfolio.currentMarketState("equity:b").get().dayState().tickCursor());
    assertTrue(!portfolio.closeAllSnapshotsToDayEnd().isPresent());
    assertEquals(9, portfolio.captureSnapshot().markets().get("equity:a").marketHistory().size());
  }

  private static void throwsUnsupportedAdvance(InMemoryFillStagedCommitRuntimePortfolio portfolio) {
    assertThrows(UnsupportedOperationException.class, portfolio::advanceSnapshotToNextTick);
  }

  private static MarketRuntimeConfigurationV1 configuration(
      boolean enabled, int maximum, String primary) {
    return new MarketRuntimeConfigurationV1(primary, enabled, maximum, true, false);
  }

  private static FillStagedCommitMarketStateV1 initialMarket(String instrumentId, long dayId) {
    try (CoreSessionRuntime runtime =
        CoreSessionRuntimeBootstrapFactory.create(
            spec(instrumentId, dayId),
            TestLedgerSnapshotDigestPortV1.INSTANCE,
            TestRuntimeCompositionIdentityPortV1.INSTANCE)) {
      return runtime.currentMarketState().get();
    }
  }

  private static FillStagedCommitMarketStateV1 marketWithCursor(
      String instrumentId, long dayId, long tickCursor) {
    FillStagedCommitMarketStateV1 initial = initialMarket(instrumentId, dayId);
    return new FillStagedCommitMarketStateV1(
        initial.snapshot(),
        initial
            .dayState()
            .withProgress(
                initial.dayState().dailyPlayerConsumed(),
                tickCursor,
                initial.dayState().lastCommittedFillSeq(),
                initial.dayState().stateVersion()),
        initial.impactState(),
        initial.instrumentStatus(),
        initial.availability(),
        initial.executablePrice());
  }

  private static Map<String, FillStagedCommitMarketStateV1> dayEndLanes() {
    Map<String, FillStagedCommitMarketStateV1> markets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    markets.put("equity:b", atDayEnd(initialMarket("equity:b", 100L)));
    markets.put("equity:a", atDayEnd(initialMarket("equity:a", 100L)));
    return markets;
  }

  private static Map<String, FillStagedCommitMarketStateV1> notDayEndLanes() {
    Map<String, FillStagedCommitMarketStateV1> markets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    markets.put("equity:b", initialMarket("equity:b", 100L));
    markets.put("equity:a", initialMarket("equity:a", 100L));
    return markets;
  }

  private static FillStagedCommitMarketStateV1 atDayEnd(FillStagedCommitMarketStateV1 initial) {
    int ticksPerDay = initial.dayState().ticksPerDay();
    int lastIndex = ticksPerDay - 1;
    LiquiditySnapshot before = initial.snapshot();
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            before.schemaVersion(),
            before.canonicalEncodingVersion(),
            before.instrumentId(),
            lastIndex,
            before.dayId(),
            before.generationId(),
            before.cleanMark(),
            before.bid(),
            before.ask(),
            before.spreadBps(),
            before.effectiveSpreadBps(),
            before.lotSizeUnits(),
            before.baseVolumeAtOpen(),
            initial.dayState().tickBudget().get(lastIndex),
            before.dailyPlayerBudget(),
            before.dailyPlayerConsumed(),
            before.permanentImpact(),
            before.temporaryImpactCapBps(),
            before.permanentImpactCapBps(),
            before.inventoryPressureBps(),
            before.inventoryPressureCapBps(),
            before.impactStateVersion(),
            before.impactStateHash(),
            before.liquidityPolicyVersion(),
            before.liquidityPolicyHash(),
            before.marketBaseSnapshotHash(),
            before.participantOpenInputId(),
            before.participantOpenInputHash(),
            before.participantLiquidityInputId(),
            before.participantLiquidityInputHash(),
            before.stateVersion() + 1L);
    org.sectorbourse.contracts.market.LiquidityDayState day =
        initial
            .dayState()
            .withProgress(
                initial.dayState().dailyPlayerConsumed(),
                ticksPerDay,
                initial.dayState().lastCommittedFillSeq(),
                initial.dayState().stateVersion() + 1L);
    return new FillStagedCommitMarketStateV1(
        snapshot,
        day,
        initial.impactState(),
        initial.instrumentStatus(),
        initial.availability(),
        initial.executablePrice());
  }

  private static MarketDayOpenBundleV1 nextDayBundle(long dayId) {
    Map<String, FillStagedCommitMarketStateV1> markets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    markets.put("equity:b", nextDayMarket("equity:b", dayId));
    markets.put("equity:a", nextDayMarket("equity:a", dayId));
    return new MarketDayOpenBundleV1(dayId, markets);
  }

  private static FillStagedCommitMarketStateV1 nextDayMarket(String instrumentId, long dayId) {
    return initialMarket(instrumentId, dayId);
  }

  private static CoreSessionBootstrapSpecV1 spec(String instrumentId, long dayId) {
    return new CoreSessionBootstrapSpecV1(
        "runtime-" + instrumentId.replace(':', '-'),
        GenerationId.of(1L),
        instrumentId,
        dayId,
        8,
        Price.ofRaw(100_000L),
        Price.ofRaw(99_990L),
        Price.ofRaw(100_010L),
        800L,
        100L,
        800L,
        impactPolicy(),
        reservationPolicy(),
        Collections.emptyList());
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(500_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        "market-math-v1");
  }

  private static OrderReservationPolicyV1 reservationPolicy() {
    return new OrderReservationPolicyV1(
        "portfolio-runtime-reservation-v1",
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        RateBps.ofMinorUnits(0L),
        Money.zero());
  }

  private static final class Shared {
    private final ReentrantMutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    private final InMemoryLedgerService ledger =
        new InMemoryLedgerService(barrier, TestLedgerSnapshotDigestPortV1.INSTANCE);
    private final InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GenerationId.of(1L), barrier);
    private final InMemoryPositionLotStore positions = new InMemoryPositionLotStore(barrier);
    private final FillStagedCommitStage3AuthorityV1 authority =
        new FillStagedCommitStage3AuthorityV1();
  }
}
