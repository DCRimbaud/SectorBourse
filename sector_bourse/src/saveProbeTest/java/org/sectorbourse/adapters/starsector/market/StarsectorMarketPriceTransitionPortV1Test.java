/*
 * 职责：验证市场价格转移端口只转发 ABI103 请求并严格解析 clean mark、bid 与 ask。
 * 边界：使用内存调用替身，不加载 DLL、启动游戏或访问存档。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.execution.fill.FillStagedMarketStatePort;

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

  private static String success(long cleanMarkRaw, long bidRaw, long askRaw) {
    return "{\"schemaVersion\":1,\"status\":\"TRANSITIONED\",\"cleanMarkRaw\":"
        + cleanMarkRaw
        + ",\"bidRaw\":"
        + bidRaw
        + ",\"askRaw\":"
        + askRaw
        + ",\"diagnosticCode\":null}";
  }
}
