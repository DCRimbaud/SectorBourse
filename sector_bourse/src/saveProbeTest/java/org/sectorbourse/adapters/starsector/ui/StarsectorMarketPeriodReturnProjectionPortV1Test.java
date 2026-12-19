/*
 * 职责：验证周期收益参考价端口的严格请求与协议结果解析。
 * 边界：使用内存调用替身，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;

class StarsectorMarketPeriodReturnProjectionPortV1Test {
  @Test
  void serializesSamplesAndParsesAvailableReference() {
    AtomicReference<String> request = new AtomicReference<String>("");
    StarsectorMarketPeriodReturnProjectionPortV1 port =
        new StarsectorMarketPeriodReturnProjectionPortV1(
            source -> {
              request.set(source);
              return availableResponse(701L);
            });
    OptionalLong result =
        port.referencePriceRaw(
            Arrays.asList(
                new CommittedPriceSampleV1(70L, 0L, Price.ofRaw(700L)),
                new CommittedPriceSampleV1(70L, 1L, Price.ofRaw(701L))),
            100L,
            30);

    assertTrue(result.isPresent());
    assertEquals(701L, result.getAsLong());
    assertTrue(request.get().contains("\"dayId\":70,\"tick\":0,\"priceRaw\":700"));
    assertTrue(request.get().contains("\"currentDayId\":100,\"lookbackDays\":30"));
    assertEquals(
        61, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_MARKET_PERIOD_RETURN_REFERENCE);
  }

  @Test
  void availableNoneAndSemanticFailureAreDistinct() {
    StarsectorMarketPeriodReturnProjectionPortV1 empty =
        new StarsectorMarketPeriodReturnProjectionPortV1(source -> availableResponse(null));
    assertFalse(
        empty
            .referencePriceRaw(Collections.<CommittedPriceSampleV1>emptyList(), 10L, 30)
            .isPresent());

    StarsectorMarketPeriodReturnProjectionPortV1 invalid =
        new StarsectorMarketPeriodReturnProjectionPortV1(
            source -> invalidResponse("SXB-RETURN-LOOKBACK"));
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> invalid.referencePriceRaw(Collections.emptyList(), 10L, 0));
    assertEquals("SXB-RETURN-LOOKBACK", failure.getMessage());
  }

  @Test
  void malformedOrInconsistentPayloadFailsClosed() {
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorMarketPeriodReturnProjectionPortV1.parseResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketPeriodReturnProjectionPortV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"AVAILABLE\","
                    + "\"referencePriceRaw\":0,\"diagnosticCode\":null}"));
  }

  private static String availableResponse(Long priceRaw) {
    return "{\"schemaVersion\":1,\"status\":\"AVAILABLE\",\"referencePriceRaw\":"
        + (priceRaw == null ? "null" : priceRaw.toString())
        + ",\"diagnosticCode\":null}";
  }

  private static String invalidResponse(String diagnostic) {
    return "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
        + "\"referencePriceRaw\":null,\"diagnosticCode\":\""
        + diagnostic
        + "\"}";
  }
}
