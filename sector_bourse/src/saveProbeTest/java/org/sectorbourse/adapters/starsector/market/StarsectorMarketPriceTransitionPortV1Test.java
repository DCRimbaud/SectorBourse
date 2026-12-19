/*
 * 职责：验证市场价格转移端口只转发 ABI103 请求并严格解析 clean mark、bid 与 ask。
 * 边界：使用内存调用替身，不加载 DLL、启动游戏或访问存档。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillImpactTransitionPolicyV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitContextV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.market.RatePpm;
import org.sectorbourse.modules.execution.fill.FillStagedCommitTestFixture;
import org.sectorbourse.testfixtures.TestMarketPriceTransitionPortV1;

class StarsectorMarketPriceTransitionPortV1Test {
  @Test
  void forwardsClosedRequestAndParsesRustTransition() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketPriceTransitionPortV1 port =
        new StarsectorMarketPriceTransitionPortV1(
            request -> {
              captured.set(request);
              return success(99_980L, 99_480L, 100_480L);
            });

    FillStagedMarketStatePort.PriceTransitionV1 result =
        port.transition("equity:aaa", "0000000001", 101L, 3L, 100_000L, 800L, 100L, 100L);

    assertEquals(99_980L, result.cleanMarkRaw());
    assertEquals(99_480L, result.bidRaw());
    assertEquals(100_480L, result.askRaw());
    assertEquals(
        "{\"instrumentId\":\"equity:aaa\",\"generationId\":\"0000000001\","
            + "\"dayId\":101,\"nextTick\":3,\"currentCleanMarkRaw\":100000,"
            + "\"tickBudgetUnits\":800,\"spreadBps\":100,\"effectiveSpreadBps\":100}",
        captured.get());
    assertEquals(103, SectorBourseNativeBridge.LIVE_OPERATION_TRANSITION_MARKET_PRICE);
  }

  @Test
  void invalidAndMalformedResponsesFailClosed() {
    StarsectorMarketPriceTransitionPortV1 invalid =
        new StarsectorMarketPriceTransitionPortV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"cleanMarkRaw\":null,\"bidRaw\":null,\"askRaw\":null,"
                    + "\"diagnosticCode\":\"SXB-PRICE-TRANSITION-PRICE\"}");
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> invalid.transition("equity:aaa", "0000000001", 101L, 3L, 0L, 800L, 100L, 100L));
    assertEquals("SXB-PRICE-TRANSITION-PRICE", failure.getMessage());

    StarsectorMarketPriceTransitionPortV1 inconsistent =
        new StarsectorMarketPriceTransitionPortV1(request -> success(100_000L, 100_001L, 100_002L));
    assertThrows(
        IllegalStateException.class,
        () ->
            inconsistent.transition(
                "equity:aaa", "0000000001", 101L, 3L, 99_000L, 800L, 100L, 100L));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorMarketPriceTransitionPortV1.parseResponse("{}"));
  }

  @Test
  void forwardsImpactRequestAndParsesFullRustState() {
    AtomicReference<String> captured = new AtomicReference<String>();
    ImpactState afterState =
        ImpactState.create(
            1,
            1,
            "equity:aaa",
            RateBps.ofMinorUnits(5L),
            RateBps.ofBps(400L),
            RateBps.ofMinorUnits(1L),
            RateBps.ofBps(400L),
            Optional.of("aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"),
            Optional.of("fill-0001"),
            0L,
            1L,
            FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION,
            2L);
    String response =
        "{\"schemaVersion\":1,\"status\":\"TRANSITIONED\","
            + "\"impactSchemaVersion\":1,\"canonicalEncodingVersion\":1,"
            + "\"instrumentId\":\"equity:aaa\",\"permanentImpact\":5,"
            + "\"permanentImpactCapBps\":4000000,\"inventoryPressureBps\":1,"
            + "\"inventoryPressureCapBps\":4000000,"
            + "\"lastPressureInputHash\":\""
            + afterState.lastPressureInputHash().get()
            + "\",\"lastPressureFillId\":\"fill-0001\",\"lastDecayTick\":0,"
            + "\"lastFillSeq\":1,\"mathAlgorithmVersion\":\""
            + FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION
            + "\",\"stateVersion\":2,\"impactStateHash\":\""
            + afterState.impactStateHash()
            + "\",\"diagnosticCode\":null}";
    StarsectorMarketPriceTransitionPortV1 port =
        new StarsectorMarketPriceTransitionPortV1(
            request -> "{}",
            request -> "{}",
            request -> {
              captured.set(request);
              return response;
            });
    FillImpactTransitionPolicyV1 policy =
        FillImpactTransitionPolicyV1.create(
            RatePpm.ofUnitInterval(500_000L),
            RateBps.ofMinorUnits(20L),
            RateBps.ofMinorUnits(100L),
            RateBps.ofMinorUnits(0L),
            FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION);
    ImpactState before =
        ImpactState.create(
            1,
            1,
            "equity:aaa",
            RateBps.ofMinorUnits(0L),
            RateBps.ofBps(400L),
            RateBps.ofMinorUnits(0L),
            RateBps.ofBps(400L),
            Optional.empty(),
            Optional.empty(),
            0L,
            0L,
            FillImpactTransitionPolicyV1.LIQUIDITY_MATH_VERSION,
            1L);

    ImpactState result =
        port.transitionImpact(
            policy,
            before,
            OrderSide.BUY,
            Quantity.ofUnits(10L),
            Quantity.ofUnits(100L),
            "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
            "fill-0001",
            0L,
            1L,
            RateBps.ofMinorUnits(5L),
            2L);

    assertEquals(afterState, result);
    assertEquals(108, SectorBourseNativeBridge.LIVE_OPERATION_TRANSITION_FILL_IMPACT);
    assertEquals(
        "{\"schemaVersion\":1,\"policy\":{\"pressureRetentionPpm\":500000,"
            + "\"pressurePerTurnoverBps\":20,\"playerPressureCapBps\":100,"
            + "\"regimePressureTargetBps\":0,"
            + "\"mathAlgorithmVersion\":\"market-math-liquidity-v2\","
            + "\"policyHash\":\""
            + policy.policyHash()
            + "\"},\"beforeState\":{\"schemaVersion\":1,\"canonicalEncodingVersion\":1,"
            + "\"instrumentId\":\"equity:aaa\",\"permanentImpact\":0,"
            + "\"permanentImpactCapBps\":4000000,\"inventoryPressureBps\":0,"
            + "\"inventoryPressureCapBps\":4000000,\"lastPressureInputHash\":null,"
            + "\"lastPressureFillId\":null,\"lastDecayTick\":0,\"lastFillSeq\":0,"
            + "\"mathAlgorithmVersion\":\"market-math-liquidity-v2\",\"stateVersion\":1,"
            + "\"impactStateHash\":\""
            + before.impactStateHash()
            + "\"},\"side\":\"BUY\",\"fillQuantityUnits\":10,"
            + "\"baseVolumeAtOpenUnits\":100,\"participantInputHash\":\""
            + "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"
            + "\",\"fillId\":\"fill-0001\",\"tick\":0,\"fillSequence\":1,"
            + "\"realizedPermanentImpactBps\":5,\"nextStateVersion\":2}",
        captured.get());
  }

  @Test
  void forwardsFillStateRequestAndParsesClosedHashesAndConsumption() {
    FillStagedCommitTestFixture.Scenario scenario = FillStagedCommitTestFixture.validScenario();
    FillStagedCommitMarketStateV1 before = scenario.beforeMarket;
    FillStagedCommitContextV1 context = scenario.context;
    FillStagedCommitMarketStateV1 expected =
        TestMarketPriceTransitionPortV1.INSTANCE.transitionFillState(
            before,
            context.beforeBudget().tick(),
            context.afterBudget().tickConsumed(),
            context.afterBudget().dayConsumed(),
            context.afterBudget().fillSequence(),
            context.afterImpactState());
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketPriceTransitionPortV1 port =
        new StarsectorMarketPriceTransitionPortV1(
            request -> "{}",
            request -> "{}",
            request -> "{}",
            request -> {
              captured.set(request);
              return fillStateResponse(expected);
            });

    FillStagedCommitMarketStateV1 actual =
        port.transitionFillState(
            before,
            context.beforeBudget().tick(),
            context.afterBudget().tickConsumed(),
            context.afterBudget().dayConsumed(),
            context.afterBudget().fillSequence(),
            context.afterImpactState());

    assertEquals(expected, actual);
    assertEquals(109, SectorBourseNativeBridge.LIVE_OPERATION_TRANSITION_FILL_MARKET_STATE);
    assertTrue(captured.get().contains("\"beforeBudgetTick\":0"));
    assertTrue(captured.get().contains("\"fillSequence\":1"));
    assertTrue(captured.get().contains("\"afterTickConsumedUnits\":10"));
    assertTrue(captured.get().contains("\"afterDayConsumedUnits\":10"));
  }

  private static String success(long cleanMarkRaw, long bidRaw, long askRaw) {
    return "{\"schemaVersion\":1,\"status\":\"TRANSITIONED\",\"cleanMarkRaw\":"
        + cleanMarkRaw
        + ",\"bidRaw\":"
        + bidRaw
        + ",\"askRaw\":"
        + askRaw
        + ",\"diagnosticCode\":null}";
  }

  private static String fillStateResponse(FillStagedCommitMarketStateV1 state) {
    StringBuilder consumed = new StringBuilder("[");
    for (int index = 0; index < state.dayState().tickConsumed().size(); index++) {
      if (index > 0) {
        consumed.append(',');
      }
      consumed.append(state.dayState().tickConsumed().get(index).units());
    }
    consumed.append(']');
    return "{\"schemaVersion\":1,\"status\":\"TRANSITIONED\","
        + "\"snapshotStateVersion\":"
        + state.snapshot().stateVersion()
        + ",\"snapshotHash\":\""
        + state.snapshot().snapshotHash()
        + "\",\"dayStateVersion\":"
        + state.dayState().stateVersion()
        + ",\"dayTickCursor\":"
        + state.dayState().tickCursor()
        + ",\"liquidityDayStateHash\":\""
        + state.dayState().liquidityDayStateHash()
        + "\",\"tickConsumedUnits\":"
        + consumed
        + ",\"diagnosticCode\":null}";
  }
}
