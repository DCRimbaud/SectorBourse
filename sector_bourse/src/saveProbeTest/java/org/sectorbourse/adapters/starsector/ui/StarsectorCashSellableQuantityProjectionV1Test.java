/*
 * 职责：验证整仓可卖数量端口的批次序列化、严格响应解析和 fail-closed 行为。
 * 边界：使用内存批次与假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;

class StarsectorCashSellableQuantityProjectionV1Test {
  @Test
  void serializesCommittedLotsAndParsesPositiveAvailableQuantity() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorCashSellableQuantityProjectionV1 projection =
        new StarsectorCashSellableQuantityProjectionV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"AVAILABLE\","
                  + "\"sellableLongUnits\":12,\"diagnosticCode\":null}";
            });

    OptionalLong units =
        projection.sellableLongUnits(
            Arrays.asList(lot("a", "equity:a", 7L), lot("b", "equity:a", 5L)), "equity:a");

    assertTrue(units.isPresent());
    assertEquals(12L, units.getAsLong());
    String request = captured.get();
    assertTrue(request.contains("\"instrumentId\":\"equity:a\""));
    assertTrue(request.contains("\"signedQuantity\":7"));
    assertTrue(request.contains("\"signedQuantity\":5"));
    assertEquals(67, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_CASH_SELLABLE_QUANTITY);
  }

  @Test
  void mapsEmptyAndRejectsInvalidOrMalformedResponses() {
    assertFalse(
        StarsectorCashSellableQuantityProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"EMPTY\","
                    + "\"sellableLongUnits\":null,\"diagnosticCode\":null}")
            .isPresent());
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorCashSellableQuantityProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"sellableLongUnits\":null,"
                    + "\"diagnosticCode\":\"SXB-CASH-SELLABLE-OVERFLOW\"}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCashSellableQuantityProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"AVAILABLE\","
                    + "\"sellableLongUnits\":0,\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCashSellableQuantityProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"EMPTY\","
                    + "\"sellableLongUnits\":null,\"diagnosticCode\":null,\"extra\":true}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorCashSellableQuantityProjectionV1.parseResponse("{}"));
  }

  private static CashTradingAccountReadViewV1.LotV1 lot(
      String lotId, String instrumentId, long quantity) {
    return new CashTradingAccountReadViewV1.LotV1(
        lotId, instrumentId, quantity, 7L, Money.ofCredits(10L), "fill-" + lotId);
  }
}
