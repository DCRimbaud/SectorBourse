/*
 * 职责：验证信用点格式化端口的模式转发、只显示缓存和 fail-closed 协议解析。
 * 边界：使用内存调用替身，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;

class StarsectorCreditAmountFormatterPortV1Test {
  @Test
  void forwardsModeAndCachesOnlyDisplayResult() {
    AtomicInteger calls = new AtomicInteger();
    AtomicReference<String> request = new AtomicReference<String>("");
    StarsectorCreditAmountFormatterPortV1 port =
        new StarsectorCreditAmountFormatterPortV1(
            true,
            source -> {
              calls.incrementAndGet();
              request.set(source);
              return response("2.15B cr");
            });

    assertEquals("2.15B cr", port.compactCredits(21_500_000_000_000L));
    assertEquals("2.15B cr", port.compactCredits(21_500_000_000_000L));

    assertEquals(1, calls.get());
    assertTrue(request.get().contains("\"minorUnits\":21500000000000"));
    assertTrue(request.get().contains("\"abbreviateLargeAmounts\":true"));
    assertTrue(request.get().contains("\"mode\":\"COMPACT_CREDITS\""));
    assertEquals(63, SectorBourseNativeBridge.LIVE_OPERATION_FORMAT_CREDIT_AMOUNT);
  }

  @Test
  void compactAndFullUseDistinctCacheKeysAndModes() {
    AtomicReference<String> lastRequest = new AtomicReference<String>("");
    StarsectorCreditAmountFormatterPortV1 port =
        new StarsectorCreditAmountFormatterPortV1(
            false,
            source -> {
              lastRequest.set(source);
              return response("1000.0000");
            });

    assertEquals("1000.0000", port.compact(10_000_000L));
    assertTrue(lastRequest.get().contains("\"mode\":\"COMPACT\""));
    assertEquals("1000.0000", port.full(10_000_000L));
    assertTrue(lastRequest.get().contains("\"mode\":\"FULL\""));
  }

  @Test
  void malformedOrFailurePayloadFailsClosed() {
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorCreditAmountFormatterPortV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"text\":null,\"diagnosticCode\":\"SXB-FORMAT-MODE\"}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorCreditAmountFormatterPortV1.parseResponse("{}"));
  }

  private static String response(String text) {
    return "{\"schemaVersion\":1,\"status\":\"FORMATTED\",\"text\":\""
        + text
        + "\",\"diagnosticCode\":null}";
  }
}
