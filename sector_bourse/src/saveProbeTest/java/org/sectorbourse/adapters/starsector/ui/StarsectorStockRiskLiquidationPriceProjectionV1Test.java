/*
 * 职责：验证强平价格估计端口的快照序列化、严格响应解析和 fail-closed 行为。
 * 边界：使用封闭内存快照和假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.risk.StockRiskMarkV1;
import org.sectorbourse.contracts.risk.StockRiskPolicyV1;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;

class StarsectorStockRiskLiquidationPriceProjectionV1Test {
  private static final String ACCOUNT = "account";
  private static final String INSTRUMENT = "eq.test";

  @Test
  void serializesClosedSnapshotFactsAndParsesEstimatedPrice() {
    StockRiskSnapshotV1 snapshot = explicitFiveTimesLongSnapshot();
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorStockRiskLiquidationPriceProjectionV1 projection =
        new StarsectorStockRiskLiquidationPriceProjectionV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"ESTIMATED\","
                  + "\"estimatedLiquidationPriceRaw\":8810572,\"diagnosticCode\":null}";
            });

    Optional<Price> result = projection.estimate(snapshot, INSTRUMENT);

    String request = captured.get();
    assertTrue(request.contains("\"instrumentId\":\"eq.test\""));
    assertTrue(request.contains("\"marginEquityMinorUnits\":2000000000"));
    assertTrue(request.contains("\"liquidationMarginMinorUnits\":920000000"));
    assertTrue(request.contains("\"riskNotionalMinorUnits\":10000000000"));
    assertTrue(request.contains("\"requiresLiquidation\":false"));
    assertEquals(8_810_572L, result.orElseThrow(AssertionError::new).raw());
    assertEquals(66, SectorBourseNativeBridge.LIVE_OPERATION_ESTIMATE_STOCK_LIQUIDATION_PRICE);
  }

  @Test
  void mapsUnavailableAndRejectsMalformedOrInconsistentResponses() {
    assertEquals(
        Optional.empty(),
        StarsectorStockRiskLiquidationPriceProjectionV1.parseResponse(
            "{\"schemaVersion\":1,\"status\":\"UNAVAILABLE\","
                + "\"estimatedLiquidationPriceRaw\":null,\"diagnosticCode\":null}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorStockRiskLiquidationPriceProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"estimatedLiquidationPriceRaw\":null,"
                    + "\"diagnosticCode\":\"SXB-RISK-LIQUIDATION-REQUEST\"}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorStockRiskLiquidationPriceProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"ESTIMATED\","
                    + "\"estimatedLiquidationPriceRaw\":null,\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorStockRiskLiquidationPriceProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"UNAVAILABLE\","
                    + "\"estimatedLiquidationPriceRaw\":null,\"diagnosticCode\":null,"
                    + "\"extra\":true}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorStockRiskLiquidationPriceProjectionV1.parseResponse("{}"));
  }

  private static StockRiskSnapshotV1 explicitFiveTimesLongSnapshot() {
    StockRiskPolicyV1 policy = StockRiskPolicyV1.currentRetailDefault();
    Money notional = Money.ofCredits(1_000_000L);
    Money initial = Money.ofCredits(200_000L);
    Money maintenance = Money.ofCredits(120_000L);
    Money warning = Money.ofCredits(140_000L);
    Money liquidation = Money.ofCredits(92_000L);
    StockRiskPositionValuationV1 position =
        new StockRiskPositionValuationV1(
            INSTRUMENT,
            1_000L,
            StockRiskMarkV1.available(Price.ofRaw(1_000L * Price.SCALE), 0L, repeat('b')),
            notional,
            initial,
            maintenance,
            warning,
            liquidation);
    Money loan = Money.ofCredits(800_000L);
    Money equity = notional.minus(loan);
    Money available = equity.minus(initial);
    Money riskBuffer = equity.minus(maintenance);
    return new StockRiskSnapshotV1(
        ACCOUNT,
        policy,
        0L,
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        Money.zero(),
        loan,
        Money.zero(),
        Money.zero(),
        notional,
        Money.zero(),
        notional,
        notional,
        equity,
        initial,
        maintenance,
        warning,
        liquidation,
        true,
        Money.zero(),
        available,
        riskBuffer,
        OptionalLong.of(200_000L),
        StockRiskStatusV1.HEALTHY,
        Arrays.asList(position));
  }

  private static String repeat(char value) {
    return new String(new char[64]).replace('\0', value);
  }
}
