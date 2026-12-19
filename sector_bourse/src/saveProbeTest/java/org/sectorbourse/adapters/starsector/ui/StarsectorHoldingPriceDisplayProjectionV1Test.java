/*
 * 职责：验证平均成本显示端口的请求序列化、严格响应解析和 fail-closed 行为。
 * 边界：使用固定点整数和假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;

class StarsectorHoldingPriceDisplayProjectionV1Test {
  @Test
  void serializesFixedPointInputsAndParsesFormattedText() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorHoldingPriceDisplayProjectionV1 projection =
        new StarsectorHoldingPriceDisplayProjectionV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"FORMATTED\","
                  + "\"text\":\"1283.3291\",\"diagnosticCode\":null}";
            });

    assertEquals("1283.3291", projection.averageCostPriceText(1_283_329_100L, 100L));
    assertEquals("{\"signedCostMinor\":1283329100,\"signedUnits\":100}", captured.get());
    assertEquals(68, SectorBourseNativeBridge.LIVE_OPERATION_FORMAT_HOLDING_AVERAGE_COST);
  }

  @Test
  void acceptsVisibleDashAndRejectsMalformedOrInvalidPayloads() {
    assertEquals(
        "-",
        StarsectorHoldingPriceDisplayProjectionV1.parseResponse(
            "{\"schemaVersion\":1,\"status\":\"FORMATTED\","
                + "\"text\":\"-\",\"diagnosticCode\":null}"));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorHoldingPriceDisplayProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"text\":null,\"diagnosticCode\":\"SXB-HOLDING-PRICE-REQUEST\"}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorHoldingPriceDisplayProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"FORMATTED\","
                    + "\"text\":\"\",\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorHoldingPriceDisplayProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"FORMATTED\","
                    + "\"text\":\"1.00\",\"diagnosticCode\":null,\"extra\":true}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorHoldingPriceDisplayProjectionV1.parseResponse("{}"));
  }
}
