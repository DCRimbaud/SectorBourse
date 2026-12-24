/*
 * 职责：验证流动性引导端口的 typed 请求映射、结果校验和 fail-closed 行为。
 * 边界：使用内存策略和生成 DTO，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeTypedOperationV1;
import org.sectorbourse.contracts.market.MarketLiquidityPolicyV1;
import org.sectorbourse.contracts.market.Price;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp070CalculateMarketLiquidityBootstrapRequestV1T;
import sxb.protocol.SxbOp070CalculateMarketLiquidityBootstrapResultV1T;

class StarsectorMarketLiquidityBootstrapProjectionV1Test {
  @Test
  void serializesPolicyAndParsesCalculatedBudgetsAndQuotes() {
    AtomicReference<SxbOp070CalculateMarketLiquidityBootstrapRequestV1T> captured =
        new AtomicReference<SxbOp070CalculateMarketLiquidityBootstrapRequestV1T>();
    StarsectorMarketLiquidityBootstrapProjectionV1 projection =
        new StarsectorMarketLiquidityBootstrapProjectionV1(
            request -> {
              captured.set(request);
              return calculated(9996L, 833L, 9996L, 9950L, 10050L);
            });

    StarsectorMarketLiquidityBootstrapProjectionV1.ResultV1 result =
        projection.calculate(
            1_000_000L, 12, Price.ofRaw(10_000L), MarketLiquidityPolicyV1.defaults());

    SxbOp070CalculateMarketLiquidityBootstrapRequestV1T request = captured.get();
    assertEquals(1_000_000L, request.getSharesOutstandingUnits());
    assertEquals(12L, request.getTicksPerDay());
    assertEquals(10_000L, request.getReferencePriceRaw());
    assertEquals(10_000L, request.getDailyLiquidityRatePpm());
    assertEquals(10_000L, request.getTotalSpreadRatePpm());
    assertEquals(1_000_000_000L, request.getMaximumDailyVolumeUnits());
    assertEquals(9_996L, result.baseVolumeUnits());
    assertEquals(833L, result.tickBudgetUnits());
    assertEquals(9_996L, result.playerBudgetUnits());
    assertEquals(9_950L, result.bid().raw());
    assertEquals(10_050L, result.ask().raw());
    assertEquals(70, LiveOperation.CALCULATE_MARKET_LIQUIDITY_BOOTSTRAP);
  }

  @Test
  void rejectsInvalidAndMalformedResponses() {
    StarsectorMarketLiquidityBootstrapProjectionV1 malformed =
        new StarsectorMarketLiquidityBootstrapProjectionV1(
            request -> {
              SxbOp070CalculateMarketLiquidityBootstrapResultV1T result =
                  calculated(9996L, 833L, 9996L, 0L, 10050L);
              result.setHasBidPriceRaw(false);
              return result;
            });
    assertThrows(
        IllegalStateException.class,
        () ->
            malformed.calculate(
                1_000_000L, 12, Price.ofRaw(10_000L), MarketLiquidityPolicyV1.defaults()));
    ResponseEnvelopeV1T invalid = new ResponseEnvelopeV1T();
    invalid.setStatus(LiveStatus.INVALID_INPUT);
    invalid.setDiagnosticCode("SXB-LIQUIDITY-INVALID-INPUT");
    assertTrue(
        assertThrows(
                IllegalArgumentException.class,
                () -> LiveRuntimeTypedOperationV1.requireStatus(invalid, LiveStatus.CALCULATED))
            .getMessage()
            .contains("SXB-LIQUIDITY-INVALID-INPUT"));
  }

  private static SxbOp070CalculateMarketLiquidityBootstrapResultV1T calculated(
      long baseVolume, long tickBudget, long playerBudget, long bidRaw, long askRaw) {
    SxbOp070CalculateMarketLiquidityBootstrapResultV1T result =
        new SxbOp070CalculateMarketLiquidityBootstrapResultV1T();
    result.setHasBaseVolumeUnits(true);
    result.setBaseVolumeUnits(baseVolume);
    result.setHasTickBudgetUnits(true);
    result.setTickBudgetUnits(tickBudget);
    result.setHasPlayerBudgetUnits(true);
    result.setPlayerBudgetUnits(playerBudget);
    result.setHasBidPriceRaw(true);
    result.setBidPriceRaw(bidRaw);
    result.setHasAskPriceRaw(true);
    result.setAskPriceRaw(askRaw);
    return result;
  }
}
