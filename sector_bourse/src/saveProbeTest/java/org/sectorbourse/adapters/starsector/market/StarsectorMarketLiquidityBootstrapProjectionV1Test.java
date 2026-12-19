/*
 * 职责：验证流动性引导端口的策略序列化、严格响应解析和 fail-closed 行为。
 * 边界：使用内存策略和假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;

class StarsectorMarketLiquidityBootstrapProjectionV1Test {
  @Test
  void serializesPolicyAndParsesCalculatedBudgetsAndQuotes() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketLiquidityBootstrapProjectionV1 projection =
        new StarsectorMarketLiquidityBootstrapProjectionV1(
            request -> {
              captured.set(request);
              return calculated(9996L, 833L, 9996L, 9950L, 10050L);
            });

    StarsectorMarketLiquidityBootstrapProjectionV1.ResultV1 result =
        projection.calculate(
            1_000_000L, 12, Price.ofRaw(10_000L), MarketLiquidityPolicyV1.defaults());

    String request = captured.get();
    assertTrue(request.contains("\"sharesOutstandingUnits\":1000000"));
    assertTrue(request.contains("\"ticksPerDay\":12"));
    assertTrue(request.contains("\"referencePriceRaw\":10000"));
    assertTrue(request.contains("\"dailyLiquidityRatePpm\":10000"));
    assertTrue(request.contains("\"totalSpreadRatePpm\":10000"));
    assertTrue(request.contains("\"maximumDailyVolumeUnits\":1000000000"));
    assertEquals(9_996L, result.baseVolumeUnits());
    assertEquals(833L, result.tickBudgetUnits());
    assertEquals(9_996L, result.playerBudgetUnits());
    assertEquals(9_950L, result.bid().raw());
    assertEquals(10_050L, result.ask().raw());
    assertEquals(70, SectorBourseNativeBridge.LIVE_OPERATION_CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP);
  }

  @Test
  void rejectsInvalidAndMalformedResponses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorMarketLiquidityBootstrapProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"baseVolumeUnits\":null,\"tickBudgetUnits\":null,"
                    + "\"playerBudgetUnits\":null,\"bidPriceRaw\":null,"
                    + "\"askPriceRaw\":null,"
                    + "\"diagnosticCode\":\"SXB-LIQUIDITY-INVALID-INPUT\"}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketLiquidityBootstrapProjectionV1.parseResponse(
                calculated(9996L, 833L, 9996L, 0L, 10050L)));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketLiquidityBootstrapProjectionV1.parseResponse(
                calculated(9996L, 833L, 9996L, 9950L, 10050L)
                    .replace("\"diagnosticCode\":null", "\"diagnosticCode\":null,\"extra\":true")));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorMarketLiquidityBootstrapProjectionV1.parseResponse("{}"));
  }

  private static String calculated(
      long baseVolume, long tickBudget, long playerBudget, long bidRaw, long askRaw) {
    return "{\"schemaVersion\":1,\"status\":\"CALCULATED\","
        + "\"baseVolumeUnits\":"
        + baseVolume
        + ",\"tickBudgetUnits\":"
        + tickBudget
        + ",\"playerBudgetUnits\":"
        + playerBudget
        + ",\"bidPriceRaw\":"
        + bidRaw
        + ",\"askPriceRaw\":"
        + askRaw
        + ",\"diagnosticCode\":null}";
  }
}
