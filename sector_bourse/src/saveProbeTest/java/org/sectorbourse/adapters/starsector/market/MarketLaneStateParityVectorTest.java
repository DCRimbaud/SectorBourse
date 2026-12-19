/*
 * 测试职责：冻结 Rust 市场 lane 与 Java 内存实现共享的确定性状态向量，覆盖组件 hash、tick/close 后状态和次日 bundle hash。
 * 关键契约：两侧必须命中同一组固定摘要与状态投影，Writer、字段顺序、长度前缀或 bundle 字段变化都必须显式失败。
 * 失败边界：仅使用进程内合同构造器与内存 portfolio，不访问游戏、原生库、存档或文件。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.execution.InMemoryFillStagedCommitRuntimePortfolio;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitStage3AuthorityV1;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.MarketObjectHashVerifier;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;
import org.sectorbourse.contracts.runtime.MarketRuntimeConfigurationV1;
import org.sectorbourse.contracts.runtime.ReentrantMutationBarrierV1;
import org.sectorbourse.modules.accounting.InMemoryLedgerService;
import org.sectorbourse.modules.accounting.InMemoryLedgerStaging;
import org.sectorbourse.modules.accounting.InMemoryPositionLotStore;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;

class MarketLaneStateParityVectorTest {
  private static final String INSTRUMENT_A = "equity:aaa";
  private static final String INSTRUMENT_B = "equity:bbb";
  private static final String GENERATION = "0000000001";
  private static final String RUST_MATH_ALGORITHM_VERSION =
      "fixedpoint-v1.strictmath-exp-q30-v1.strictmath-sqrt-q30-v1";
  private static final String RUST_BUNDLE_HASH =
      "a50a53a7d19fecb132d5b93741e7b16df425b5ebe499c60f62637e2fa7db212d";

  @Test
  void deterministicFixtureMatchesRustHashesAcrossTickCloseAndBundle() {
    Map<String, FillStagedCommitMarketStateV1> initial = initialMarkets(100L);
    assertLaneHashes(
        "initial." + INSTRUMENT_A,
        initial.get(INSTRUMENT_A),
        "d147e287417aca57a43ce851a6731a3656b8aba5e028fdcb2ab09791cca4b6fb",
        "bab8b4dbc604265b7940250b82236555e4fd36374807addb3816bd8e7cf7be14",
        "b99ef08f4d7a785b442089e7301654992e29abccdcad3307714cb65216d7f4ff");
    assertLaneHashes(
        "initial." + INSTRUMENT_B,
        initial.get(INSTRUMENT_B),
        "5a7758afed942184d18a2028c93aa07aa3cf4001433804f7c2eec1a8e58bc8d2",
        "fdc3794317838b95a46868d2a8ba1d6fc9918fba0c8a654092d8a79003267e16",
        "036ef8baf787cf67889c0990b193b10e31f441ac9c94cef0de3208e581a1257d");
    assertLaneState(
        initial.get(INSTRUMENT_A), 100L, 0L, 0L, 1L, 1L, 100_000L, 99_500L, 100_500L, 100_500L);
    Shared shared = new Shared();
    InMemoryFillStagedCommitRuntimePortfolio portfolio =
        new InMemoryFillStagedCommitRuntimePortfolio(
            shared.staging,
            initial,
            shared.barrier,
            null,
            impactPolicy(),
            shared.positions,
            shared.authority,
            new MarketRuntimeConfigurationV1(INSTRUMENT_A, true, 2, true, false),
            TestMarketPriceTransitionPortV1.INSTANCE);

    assertInstrumentOrder(portfolio);

    Optional<Map<String, FillStagedCommitMarketStateV1>> first =
        portfolio.advanceAllSnapshotsToNextTick();
    assertTrue(first.isPresent());
    assertEquals(first.get(), portfolio.captureCurrentMarkets());
    assertLaneHashes(
        "tick1." + INSTRUMENT_A,
        first.get().get(INSTRUMENT_A),
        "7be64d3c54c5854ca39d852dbb756c7ed6464bc072a6bb11d42069ecaf74dfcf",
        "40b3d01650b1c36d2e5eeb36d95c809d47df3f42e1451181171012d148371557",
        "b99ef08f4d7a785b442089e7301654992e29abccdcad3307714cb65216d7f4ff");
    assertLaneHashes(
        "tick1." + INSTRUMENT_B,
        first.get().get(INSTRUMENT_B),
        "32ba1379e9dd5c5ec02f17c045dd5dda18e1fee7deacd71db0d58a0283ca0259",
        "9d0225cdc68a520cd37702745b6414d3475de51fca2df35e6e615782976e0888",
        "036ef8baf787cf67889c0990b193b10e31f441ac9c94cef0de3208e581a1257d");
    assertLaneState(
        first.get().get(INSTRUMENT_A), 100L, 1L, 1L, 2L, 2L, 100_070L, 99_569L, 100_571L, 100_070L);
    assertLaneState(
        first.get().get(INSTRUMENT_B), 100L, 1L, 1L, 2L, 2L, 100_050L, 99_549L, 100_551L, 100_050L);

    Optional<Map<String, FillStagedCommitMarketStateV1>> second =
        portfolio.advanceAllSnapshotsToNextTick();
    assertTrue(second.isPresent());
    assertEquals(second.get(), portfolio.captureCurrentMarkets());
    assertLaneHashes(
        "tick2." + INSTRUMENT_A,
        second.get().get(INSTRUMENT_A),
        "e3f0a12d2282cfc67df3cc7958a178585d027bfb567219249faa2ec0e5e0965d",
        "7cedefa98b7ceb10f4a60f7b8e06fbc690f84bed1d97b7f5a90e5eb3e24357f9",
        "b99ef08f4d7a785b442089e7301654992e29abccdcad3307714cb65216d7f4ff");
    assertLaneHashes(
        "tick2." + INSTRUMENT_B,
        second.get().get(INSTRUMENT_B),
        "24ffe35213f635af8397cca77ffb9d9753fa47390583a2c165349e56cd82a50b",
        "6b46edeba2ede22277e8b1b2d14e46efbd9655f9564bf9a10f12114a7c594d49",
        "036ef8baf787cf67889c0990b193b10e31f441ac9c94cef0de3208e581a1257d");
    assertLaneState(
        second.get().get(INSTRUMENT_A),
        100L,
        2L,
        2L,
        3L,
        3L,
        100_121L,
        99_620L,
        100_622L,
        100_121L);
    assertLaneState(
        second.get().get(INSTRUMENT_B), 100L, 2L, 2L, 3L, 3L, 99_999L, 99_499L, 100_499L, 99_999L);
    assertFalse(portfolio.advanceAllSnapshotsToNextTick().isPresent());

    FillStagedCommitMarketStateV1 beforeCloseA =
        portfolio.currentMarketState(INSTRUMENT_A).orElseThrow();
    FillStagedCommitMarketStateV1 beforeCloseB =
        portfolio.currentMarketState(INSTRUMENT_B).orElseThrow();
    Optional<Map<String, FillStagedCommitMarketStateV1>> closed =
        portfolio.closeAllSnapshotsToDayEnd();
    assertTrue(closed.isPresent());
    FillStagedCommitMarketStateV1 closedA = closed.get().get(INSTRUMENT_A);
    FillStagedCommitMarketStateV1 closedB = closed.get().get(INSTRUMENT_B);
    assertEquals(closed.get(), portfolio.captureCurrentMarkets());
    assertLaneHashes(
        "close." + INSTRUMENT_A,
        closedA,
        "cd61f501de96a378d28e3a50ccc641afa8390aa464c2a5eaeff246c8ca85a7bc",
        "145c6f6fbc08cb7bdd10a4d744d598aebc87f1c623a742a3e251e0009d169945",
        "b99ef08f4d7a785b442089e7301654992e29abccdcad3307714cb65216d7f4ff");
    assertLaneHashes(
        "close." + INSTRUMENT_B,
        closedB,
        "abdafa4a4a5950c1df12e96db28297500f3a5acc26ac6d53f49a4f20dc36abc4",
        "b5b1800eb0afbc14fbce403945af8f206527fa3832bdd3b7694818c13ba386b8",
        "036ef8baf787cf67889c0990b193b10e31f441ac9c94cef0de3208e581a1257d");
    assertLaneState(closedA, 100L, 2L, 3L, 4L, 4L, 100_121L, 99_620L, 100_622L, 100_121L);
    assertLaneState(closedB, 100L, 2L, 3L, 4L, 4L, 99_999L, 99_499L, 100_499L, 99_999L);
    assertEquals(beforeCloseA.snapshot().cleanMark(), closedA.snapshot().cleanMark());
    assertEquals(beforeCloseA.snapshot().bid(), closedA.snapshot().bid());
    assertEquals(beforeCloseA.snapshot().ask(), closedA.snapshot().ask());
    assertEquals(beforeCloseA.executablePrice(), closedA.executablePrice());
    assertEquals(beforeCloseA.impactState(), closedA.impactState());
    assertEquals(beforeCloseB.snapshot().cleanMark(), closedB.snapshot().cleanMark());
    assertEquals(beforeCloseB.snapshot().bid(), closedB.snapshot().bid());
    assertEquals(beforeCloseB.snapshot().ask(), closedB.snapshot().ask());
    assertEquals(beforeCloseB.executablePrice(), closedB.executablePrice());
    assertEquals(beforeCloseB.impactState(), closedB.impactState());
    assertFalse(portfolio.closeAllSnapshotsToDayEnd().isPresent());

    MarketDayOpenBundleV1 bundle = nextDayBundle(101L);
    assertLaneHashes(
        "day101." + INSTRUMENT_A,
        bundle.markets().get(INSTRUMENT_A),
        "b7751de73df5023dec9c89faefa801defc65fc1df3a599cf62fc7d13a7540749",
        "4067594ed76bf670c9fcb1ebbc0648ba37dced59e8288e1c0289b5e188b1e184",
        "b99ef08f4d7a785b442089e7301654992e29abccdcad3307714cb65216d7f4ff");
    assertLaneHashes(
        "day101." + INSTRUMENT_B,
        bundle.markets().get(INSTRUMENT_B),
        "08604e1748e01fa578ef64c659ebae339d9893ae32cb3f7dab764cf90b76b286",
        "23a1884a71dd4fb84df090f5d3d354a5b116630cbfd1fdf988dd1f314745a51d",
        "036ef8baf787cf67889c0990b193b10e31f441ac9c94cef0de3208e581a1257d");
    assertEquals(Arrays.asList(INSTRUMENT_A, INSTRUMENT_B), bundle.instrumentIds());
    assertEquals(RUST_BUNDLE_HASH, bundle.bundleHash());

    Map<String, FillStagedCommitMarketStateV1> opened = portfolio.applyNextDayOpen(bundle);
    assertEquals(bundle.markets(), opened);
    assertLaneState(
        opened.get(INSTRUMENT_A), 101L, 0L, 0L, 1L, 1L, 100_000L, 99_500L, 100_500L, 100_500L);
    assertLaneState(
        opened.get(INSTRUMENT_B), 101L, 0L, 0L, 1L, 1L, 100_000L, 99_500L, 100_500L, 100_500L);
  }

  private static void assertInstrumentOrder(InMemoryFillStagedCommitRuntimePortfolio portfolio) {
    assertEquals(Arrays.asList(INSTRUMENT_A, INSTRUMENT_B), portfolio.instrumentIds());
    assertNotNull(portfolio.currentMarketState(INSTRUMENT_A).orElse(null));
    assertNotNull(portfolio.currentMarketState(INSTRUMENT_B).orElse(null));
  }

  private static void assertLaneHashes(
      String label,
      FillStagedCommitMarketStateV1 state,
      String snapshotHash,
      String dayHash,
      String impactHash) {
    assertEquals(snapshotHash, state.snapshot().snapshotHash(), label + ".snapshot");
    assertEquals(dayHash, state.dayState().liquidityDayStateHash(), label + ".day");
    assertEquals(impactHash, state.impactState().impactStateHash(), label + ".impact");
    assertEquals(
        MarketObjectHashVerifier.OfflineMarketVerificationStatusV1.MATCH,
        MarketObjectHashVerifier.verifyLiquiditySnapshot(state.snapshot()).status(),
        label + ".snapshotRecompute");
    assertEquals(
        MarketObjectHashVerifier.OfflineMarketVerificationStatusV1.MATCH,
        MarketObjectHashVerifier.verifyLiquidityDayState(state.dayState()).status(),
        label + ".dayRecompute");
    assertEquals(
        MarketObjectHashVerifier.OfflineMarketVerificationStatusV1.MATCH,
        MarketObjectHashVerifier.verifyImpactState(state.impactState()).status(),
        label + ".impactRecompute");
  }

  private static void assertLaneState(
      FillStagedCommitMarketStateV1 state,
      long dayId,
      long tick,
      long tickCursor,
      long snapshotVersion,
      long dayVersion,
      long cleanMarkRaw,
      long bidRaw,
      long askRaw,
      long executableRaw) {
    assertEquals(dayId, state.snapshot().dayId());
    assertEquals(dayId, state.dayState().dayId());
    assertEquals(tick, state.snapshot().tick());
    assertEquals(tickCursor, state.dayState().tickCursor());
    assertEquals(snapshotVersion, state.snapshot().stateVersion());
    assertEquals(dayVersion, state.dayState().stateVersion());
    assertEquals(cleanMarkRaw, state.snapshot().cleanMark().raw());
    assertEquals(bidRaw, state.snapshot().bid().raw());
    assertEquals(askRaw, state.snapshot().ask().raw());
    assertEquals(executableRaw, state.executablePrice().raw());
    assertEquals(0L, state.dayState().dailyPlayerConsumed().units());
    assertEquals(InstrumentStatus.ACTIVE, state.instrumentStatus());
    assertEquals(InstrumentAvailability.TRADABLE, state.availability());
    assertTrue(state.dayState().tickConsumed().stream().allMatch(value -> value.units() == 0L));
  }

  private static MarketDayOpenBundleV1 nextDayBundle(long dayId) {
    return new MarketDayOpenBundleV1(dayId, initialMarkets(dayId));
  }

  private static Map<String, FillStagedCommitMarketStateV1> initialMarkets(long dayId) {
    Map<String, FillStagedCommitMarketStateV1> markets =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    markets.put(INSTRUMENT_B, lane(INSTRUMENT_B, dayId));
    markets.put(INSTRUMENT_A, lane(INSTRUMENT_A, dayId));
    return markets;
  }

  private static FillStagedCommitMarketStateV1 lane(String instrumentId, long dayId) {
    ImpactState impact =
        ImpactState.create(
            1,
            1,
            instrumentId,
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(50_000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(40_000L),
            Optional.<String>empty(),
            Optional.<String>empty(),
            0L,
            0L,
            RUST_MATH_ALGORITHM_VERSION,
            1L);
    LiquidityDayState day =
        LiquidityDayState.create(
            1,
            1,
            instrumentId,
            dayId,
            GENERATION,
            2L,
            "b".repeat(64),
            "participant.open.0001",
            "d".repeat(64),
            Quantity.ofUnits(1_000_000L),
            3,
            1L,
            "f".repeat(64),
            Arrays.asList(
                Quantity.ofUnits(400_000L),
                Quantity.ofUnits(700_000L),
                Quantity.ofUnits(1_000_000L)),
            Arrays.asList(
                Quantity.ofUnits(400_000L), Quantity.ofUnits(300_000L), Quantity.ofUnits(300_000L)),
            "c".repeat(64),
            RatePpm.ofUnitInterval(500_000L),
            Quantity.ofUnits(1_000_000L),
            Quantity.ofUnits(0L),
            Arrays.asList(Quantity.ofUnits(0L), Quantity.ofUnits(0L), Quantity.ofUnits(0L)),
            0L,
            0L,
            1L);
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            1,
            1,
            instrumentId,
            0L,
            dayId,
            GENERATION,
            Price.ofRaw(100_000L),
            Price.ofRaw(99_500L),
            Price.ofRaw(100_500L),
            RateBps.ofMinorUnits(100L),
            RateBps.ofMinorUnits(100L),
            Quantity.ofUnits(1L),
            Quantity.ofUnits(1_000_000L),
            Quantity.ofUnits(400_000L),
            Quantity.ofUnits(1_000_000L),
            Quantity.ofUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(50_000L),
            RateBps.ofMinorUnits(50_000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(40_000L),
            impact.stateVersion(),
            impact.impactStateHash(),
            2L,
            "b".repeat(64),
            "a".repeat(64),
            "participant.open.0001",
            "d".repeat(64),
            "participant.liquidity.0001",
            "e".repeat(64),
            1L);
    return new FillStagedCommitMarketStateV1(
        snapshot,
        day,
        impact,
        InstrumentStatus.ACTIVE,
        InstrumentAvailability.TRADABLE,
        Price.ofRaw(100_500L));
  }

  private static FillImpactTransitionPolicyV1 impactPolicy() {
    return FillImpactTransitionPolicyV1.create(
        RatePpm.ofUnitInterval(500_000L),
        RateBps.ofMinorUnits(20L),
        RateBps.ofMinorUnits(100L),
        RateBps.ofMinorUnits(0L),
        FillImpactTransitionPolicyV1.LINEAR_MATH_VERSION);
  }

  private static final class Shared {
    private final ReentrantMutationBarrierV1 barrier = new ReentrantMutationBarrierV1();
    private final InMemoryLedgerService ledger = new InMemoryLedgerService(barrier);
    private final InMemoryLedgerStaging staging =
        new InMemoryLedgerStaging(ledger, GenerationId.of(1L), barrier);
    private final InMemoryPositionLotStore positions = new InMemoryPositionLotStore(barrier);
    private final FillStagedCommitStage3AuthorityV1 authority =
        new FillStagedCommitStage3AuthorityV1();
  }
}
