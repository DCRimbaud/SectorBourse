/*
 * 职责：验证 ABI107 lane 推进请求、派生标量解析、空转换与稳定拒绝传播。
 * 边界：使用内存替身构造完整不可变市场状态，不加载 DLL 或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.persistence.memory.StrictJson;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.LiquidityDayState;
import org.sectorbourse.contracts.market.LiquiditySnapshot;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.contracts.runtime.MarketDayOpenBundleV1;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;

class StarsectorMarketLaneTransitionPortV1Test {
  private static final String HASH_A = repeat('a');
  private static final String HASH_B = repeat('b');
  private static final String HASH_C = repeat('c');
  private static final String HASH_D = repeat('d');
  private static final String HASH_E = repeat('e');

  @Test
  void exposesAbi107AndCopiesRustDerivedTransitionScalars() {
    assertEquals(107, SectorBourseNativeBridge.LIVE_OPERATION_TRANSITION_MARKET_LANE);
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketPriceTransitionPortV1 port =
        new StarsectorMarketPriceTransitionPortV1(
            request -> {
              throw new AssertionError("ABI103 must not be used for lane transition");
            },
            request -> {
              captured.set(request);
              return transitioned(1, 1, 2, 2, 100, 100_050L, 99_950L, 100_150L, 100_050L);
            });
    FillStagedCommitMarketStateV1 before = marketState(0, 0);

    Optional<FillStagedCommitMarketStateV1> next = port.advanceSnapshotToNextTick(before);

    assertTrue(next.isPresent());
    assertEquals(1L, next.get().snapshot().tick());
    assertEquals(1L, next.get().dayState().tickCursor());
    assertEquals(2L, next.get().snapshot().stateVersion());
    assertEquals(2L, next.get().dayState().stateVersion());
    assertEquals(100_050L, next.get().snapshot().cleanMark().raw());
    assertEquals(100_050L, next.get().executablePrice().raw());
    assertEquals(before.participantContext(), next.get().participantContext());
    Map<String, Object> request = StrictJson.parseObject(captured.get());
    assertEquals("ADVANCE_TICK", request.get("operation"));
    @SuppressWarnings("unchecked")
    Map<String, Object> state = (Map<String, Object>) request.get("state");
    assertEquals("ACTIVE", state.get("instrumentStatus"));
    assertEquals("TRADABLE", state.get("availability"));
    assertEquals("equity:a", ((Map<?, ?>) state.get("snapshot")).get("instrumentId"));
  }

  @Test
  void closeAndRejectedTransitionsFailClosed() {
    FillStagedCommitMarketStateV1 before = marketState(3, 3);
    StarsectorMarketPriceTransitionPortV1 noTransition =
        new StarsectorMarketPriceTransitionPortV1(
            request -> transitioned(0, 0, 0, 0, 0, 0, 0, 0, 0),
            request -> emptyResponse("NO_TRANSITION", null));
    assertFalse(noTransition.closeDay(before).isPresent());

    StarsectorMarketPriceTransitionPortV1 rejected =
        new StarsectorMarketPriceTransitionPortV1(
            request -> emptyResponse("NO_TRANSITION", null),
            request -> emptyResponse("INVALID_INPUT", "SXB-MARKET-LANE-STATE"));
    IllegalArgumentException failure =
        assertThrows(IllegalArgumentException.class, () -> rejected.closeDay(before));
    assertEquals("SXB-MARKET-LANE-STATE", failure.getMessage());
  }

  @Test
  void rejectsNonCanonicalOrPartialTransitionPayloads() {
    FillStagedCommitMarketStateV1 before = marketState(0, 0);
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketPriceTransitionPortV1.parseLaneResponse(
                "{\"schemaVersion\":1,\"status\":\"TRANSITIONED\",\"snapshotTick\":1}", before));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketPriceTransitionPortV1.parseLaneResponse(
                transitioned(1, 1, 2, 2, 100, 100_050L, 99_950L, 100_150L, 100_050L)
                    .replace("\"schemaVersion\":1,", "\"schemaVersion\":1,\"extra\":1,"),
                before));
  }

  @Test
  void forwardsAbi111LaneSetTransitionsAndPreservesClosedHashes() {
    assertEquals(111, SectorBourseNativeBridge.LIVE_OPERATION_TRANSITION_MARKET_LANE_SET);
    FillStagedCommitMarketStateV1 before = marketState(0L, 0L);
    Map<String, FillStagedCommitMarketStateV1> expectedMap =
        TestMarketPriceTransitionPortV1.INSTANCE
            .advanceAllSnapshotsToNextTick(Collections.singletonMap("equity:a", before))
            .orElseThrow();
    FillStagedCommitMarketStateV1 expected = expectedMap.get("equity:a");
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketPriceTransitionPortV1 port =
        new StarsectorMarketPriceTransitionPortV1(
            request -> {
              throw new AssertionError("ABI103 must not be used for lane-set transition");
            },
            request -> {
              throw new AssertionError("ABI107 must not be used for lane-set transition");
            },
            request -> {
              throw new AssertionError("ABI108 must not be used for lane-set transition");
            },
            request -> {
              throw new AssertionError("ABI109 must not be used for lane-set transition");
            },
            request -> {
              captured.set(request);
              return laneSetTransitioned(expected, null);
            });

    Optional<Map<String, FillStagedCommitMarketStateV1>> advanced =
        port.advanceAllSnapshotsToNextTick(Collections.singletonMap("equity:a", before));

    assertTrue(advanced.isPresent());
    assertEquals(expectedMap, advanced.get());
    Map<String, Object> requestJson = StrictJson.parseObject(captured.get());
    assertEquals("ADVANCE_ALL_TICK", requestJson.get("operation"));
    @SuppressWarnings("unchecked")
    Map<String, Object> markets = (Map<String, Object>) requestJson.get("markets");
    assertEquals(Collections.singleton("equity:a"), markets.keySet());

    FillStagedCommitMarketStateV1 dayEnd = marketState(3L, 3L);
    Map<String, FillStagedCommitMarketStateV1> closed =
        Collections.singletonMap("equity:a", dayEnd);
    Optional<Map<String, FillStagedCommitMarketStateV1>> closedExpected =
        TestMarketPriceTransitionPortV1.INSTANCE.closeAllSnapshotsToDayEnd(closed);
    StarsectorMarketPriceTransitionPortV1 closePort =
        new StarsectorMarketPriceTransitionPortV1(
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> laneSetTransitioned(closedExpected.orElseThrow().get("equity:a"), null));
    assertEquals(closedExpected, closePort.closeAllSnapshotsToDayEnd(closed));
  }

  @Test
  void appliesAbi111NextDayOpenAndRejectsInconsistentBundleHash() {
    Map<String, FillStagedCommitMarketStateV1> closed =
        new LinkedHashMap<String, FillStagedCommitMarketStateV1>();
    closed.put("equity:a", marketState(3L, 4L));
    FillStagedCommitMarketStateV1 nextDay = marketState(8L, 0L, 0L);
    MarketDayOpenBundleV1 bundle =
        new MarketDayOpenBundleV1(8L, Collections.singletonMap("equity:a", nextDay));
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketPriceTransitionPortV1 port =
        new StarsectorMarketPriceTransitionPortV1(
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> {
              captured.set(request);
              return laneSetTransitioned(nextDay, bundle.bundleHash());
            });

    Map<String, FillStagedCommitMarketStateV1> opened = port.applyNextDayOpen(closed, bundle);

    assertEquals(bundle.markets(), opened);
    Map<String, Object> requestJson = StrictJson.parseObject(captured.get());
    assertEquals("APPLY_NEXT_DAY_OPEN", requestJson.get("operation"));
    assertEquals(Long.valueOf(8L), requestJson.get("dayId"));
    assertTrue(requestJson.containsKey("bundleMarkets"));

    StarsectorMarketPriceTransitionPortV1 wrongHash =
        new StarsectorMarketPriceTransitionPortV1(
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> laneSetTransitioned(nextDay, repeat('0')));
    assertThrows(IllegalStateException.class, () -> wrongHash.applyNextDayOpen(closed, bundle));
  }

  @Test
  void unboundLaneSetPortAndMalformedAbi111PayloadsFailClosed() {
    FillStagedCommitMarketStateV1 before = marketState(0L, 0L);
    StarsectorMarketPriceTransitionPortV1 unbound =
        new StarsectorMarketPriceTransitionPortV1(request -> emptyResponse("NO_TRANSITION", null));
    assertThrows(
        IllegalStateException.class,
        () -> unbound.advanceAllSnapshotsToNextTick(Collections.singletonMap("equity:a", before)));

    StarsectorMarketPriceTransitionPortV1 rejected =
        new StarsectorMarketPriceTransitionPortV1(
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> {
              throw new AssertionError();
            },
            request -> laneSetEmpty("INVALID_INPUT", "SXB-MARKET-LANE-CLOCK"));
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () ->
                rejected.advanceAllSnapshotsToNextTick(
                    Collections.singletonMap("equity:a", before)));
    assertEquals("SXB-MARKET-LANE-CLOCK", failure.getMessage());
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketPriceTransitionPortV1.parseLaneSetTransitionResponse(
                "{\"schemaVersion\":1,\"status\":\"NO_TRANSITION\",\"states\":null,"
                    + "\"bundleHash\":null,\"diagnosticCode\":null,\"extra\":1}",
                Collections.singletonMap("equity:a", before)));
  }

  private static String transitioned(
      long tick,
      long cursor,
      long snapshotVersion,
      long dayVersion,
      long tickBudget,
      long cleanMark,
      long bid,
      long ask,
      long executable) {
    return "{\"schemaVersion\":1,\"status\":\"TRANSITIONED\",\"snapshotTick\":"
        + tick
        + ",\"dayTickCursor\":"
        + cursor
        + ",\"snapshotStateVersion\":"
        + snapshotVersion
        + ",\"dayStateVersion\":"
        + dayVersion
        + ",\"tickBudgetUnits\":"
        + tickBudget
        + ",\"cleanMarkRaw\":"
        + cleanMark
        + ",\"bidRaw\":"
        + bid
        + ",\"askRaw\":"
        + ask
        + ",\"executablePriceRaw\":"
        + executable
        + ",\"diagnosticCode\":null}";
  }

  private static String emptyResponse(String status, String diagnostic) {
    return "{\"schemaVersion\":1,\"status\":\""
        + status
        + "\",\"snapshotTick\":null,\"dayTickCursor\":null,\"snapshotStateVersion\":null,"
        + "\"dayStateVersion\":null,\"tickBudgetUnits\":null,\"cleanMarkRaw\":null,"
        + "\"bidRaw\":null,\"askRaw\":null,\"executablePriceRaw\":null,\"diagnosticCode\":"
        + (diagnostic == null ? "null" : "\"" + diagnostic + "\"")
        + "}";
  }

  private static String laneSetTransitioned(
      FillStagedCommitMarketStateV1 state, String bundleHash) {
    return "{\"schemaVersion\":1,\"status\":\"TRANSITIONED\",\"states\":["
        + laneSetState(state)
        + "],\"bundleHash\":"
        + (bundleHash == null ? "null" : "\"" + bundleHash + "\"")
        + ",\"diagnosticCode\":null}";
  }

  private static String laneSetState(FillStagedCommitMarketStateV1 state) {
    return "{\"instrumentId\":\""
        + state.snapshot().instrumentId()
        + "\",\"snapshotTick\":"
        + state.snapshot().tick()
        + ",\"dayTickCursor\":"
        + state.dayState().tickCursor()
        + ",\"snapshotStateVersion\":"
        + state.snapshot().stateVersion()
        + ",\"dayStateVersion\":"
        + state.dayState().stateVersion()
        + ",\"tickBudgetUnits\":"
        + state.snapshot().tickBudget().units()
        + ",\"cleanMarkRaw\":"
        + state.snapshot().cleanMark().raw()
        + ",\"bidRaw\":"
        + state.snapshot().bid().raw()
        + ",\"askRaw\":"
        + state.snapshot().ask().raw()
        + ",\"executablePriceRaw\":"
        + state.executablePrice().raw()
        + ",\"snapshotHash\":\""
        + state.snapshot().snapshotHash()
        + "\",\"liquidityDayStateHash\":\""
        + state.dayState().liquidityDayStateHash()
        + "\",\"impactStateHash\":\""
        + state.impactState().impactStateHash()
        + "\"}";
  }

  private static String laneSetEmpty(String status, String diagnostic) {
    return "{\"schemaVersion\":1,\"status\":\""
        + status
        + "\",\"states\":null,\"bundleHash\":null,\"diagnosticCode\":"
        + (diagnostic == null ? "null" : "\"" + diagnostic + "\"")
        + "}";
  }

  private static FillStagedCommitMarketStateV1 marketState(long tick, long cursor) {
    return marketState(7L, tick, cursor);
  }

  private static FillStagedCommitMarketStateV1 marketState(long dayId, long tick, long cursor) {
    ImpactState impact =
        ImpactState.create(
            1,
            1,
            "equity:a",
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(8_000_000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(8_000_000L),
            Optional.<String>empty(),
            Optional.<String>empty(),
            0L,
            0L,
            "fixedpoint-v1",
            1L);
    List<Quantity> budgets =
        new ArrayList<Quantity>(
            Arrays.asList(
                Quantity.ofUnits(100L),
                Quantity.ofUnits(100L),
                Quantity.ofUnits(100L),
                Quantity.ofUnits(100L)));
    List<Quantity> cumulative =
        new ArrayList<Quantity>(
            Arrays.asList(
                Quantity.ofUnits(100L),
                Quantity.ofUnits(200L),
                Quantity.ofUnits(300L),
                Quantity.ofUnits(400L)));
    List<Quantity> consumed =
        new ArrayList<Quantity>(
            Arrays.asList(
                Quantity.ofUnits(0L),
                Quantity.ofUnits(0L),
                Quantity.ofUnits(0L),
                Quantity.ofUnits(0L)));
    LiquidityDayState day =
        LiquidityDayState.create(
            1,
            1,
            "equity:a",
            dayId,
            "0000000001",
            1L,
            HASH_A,
            "participant-open",
            HASH_B,
            Quantity.ofUnits(400L),
            4,
            1L,
            HASH_C,
            cumulative,
            budgets,
            HASH_D,
            RatePpm.ofUnitInterval(1_000_000L),
            Quantity.ofUnits(400L),
            Quantity.ofUnits(0L),
            consumed,
            cursor,
            0L,
            1L);
    LiquiditySnapshot snapshot =
        LiquiditySnapshot.create(
            1,
            1,
            "equity:a",
            tick,
            dayId,
            "0000000001",
            Price.ofRaw(100_000L),
            Price.ofRaw(99_500L),
            Price.ofRaw(100_500L),
            RateBps.ofMinorUnits(1_000_000L),
            RateBps.ofMinorUnits(1_000_000L),
            Quantity.ofUnits(1L),
            Quantity.ofUnits(400L),
            budgets.get(Math.toIntExact(tick)),
            Quantity.ofUnits(400L),
            Quantity.ofUnits(0L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(8_000_000L),
            RateBps.ofMinorUnits(8_000_000L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofMinorUnits(8_000_000L),
            1L,
            impact.impactStateHash(),
            1L,
            HASH_A,
            HASH_E,
            "participant-open",
            HASH_B,
            "participant-liquidity",
            HASH_C,
            1L);
    return new FillStagedCommitMarketStateV1(
        snapshot,
        day,
        impact,
        InstrumentStatus.ACTIVE,
        InstrumentAvailability.TRADABLE,
        Price.ofRaw(100_500L),
        Optional.<org.sectorbourse.contracts.participant.ParticipantMarketContextV1>empty());
  }

  private static String repeat(char value) {
    return String.join("", Collections.nCopies(64, Character.toString(value)));
  }
}
