/*
 * 职责：验证市场冲击开盘投影端口的压力序列化、严格响应解析和 fail-closed 行为。
 * 边界：使用内存 ImpactState 和假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.market.ImpactState;
import org.sectorbourse.contracts.market.RateBps;

class StarsectorPlayerMarketImpactProjectionV1Test {
  @Test
  void serializesInventoryPressureAndProjectsRawAndWholeBps() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorPlayerMarketImpactProjectionV1 projection =
        new StarsectorPlayerMarketImpactProjectionV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                  + "\"openPriceMoveRawBps\":370000,\"openPriceMoveBps\":37,"
                  + "\"diagnosticCode\":null}";
            });

    assertEquals(370_000L, projection.openPriceMoveRawBps(impact()));
    assertEquals("{\"inventoryPressureBpsMinorUnits\":370000}", captured.get());
    assertEquals(37L, projection.openPriceMoveBps(impact()));
    assertEquals(69, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_PLAYER_MARKET_IMPACT);
  }

  @Test
  void rejectsInvalidOrMalformedResponses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorPlayerMarketImpactProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"openPriceMoveRawBps\":null,\"openPriceMoveBps\":null,"
                    + "\"diagnosticCode\":\"SXB-MARKET-IMPACT-INPUT\"}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPlayerMarketImpactProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                    + "\"openPriceMoveRawBps\":370000,\"openPriceMoveBps\":null,"
                    + "\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPlayerMarketImpactProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                    + "\"openPriceMoveRawBps\":0,\"openPriceMoveBps\":0,"
                    + "\"diagnosticCode\":null,\"extra\":true}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorPlayerMarketImpactProjectionV1.parseResponse("{}"));
  }

  private static ImpactState impact() {
    return ImpactState.create(
        1,
        1,
        "equity:aaa",
        RateBps.ofBps(0L),
        RateBps.ofBps(100L),
        RateBps.ofBps(37L),
        RateBps.ofBps(100L),
        Optional.<String>empty(),
        Optional.<String>empty(),
        0L,
        0L,
        "market-math-v1",
        1L);
  }
}
