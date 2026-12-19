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

  private static FillStagedCommitMarketStateV1 marketState(long tick, long cursor) {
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
            7L,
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
            7L,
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
