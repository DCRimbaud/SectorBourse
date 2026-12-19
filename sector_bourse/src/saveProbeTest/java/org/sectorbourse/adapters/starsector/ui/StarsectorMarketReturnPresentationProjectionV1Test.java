/*
 * 职责：验证行情周期收益展示端口的 ABI74 请求、严格解析和 Rust 缓存值读取。
 * 边界：使用假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.StarsectorMarketReturnPresentationProjectionV1.StatusV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorMarketReturnPresentationProjectionV1.ViewV1;

class StarsectorMarketReturnPresentationProjectionV1Test {
  @Test
  void serializesAvailableRequestAndReadsRustCachedChange() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketReturnPresentationProjectionV1 projection =
        new StarsectorMarketReturnPresentationProjectionV1(
            request -> {
              captured.set(request);
              return projectedAvailable(10_500L, 10_000L, 50_000L);
            });

    ViewV1 view = projection.available(10_500L, 10_000L);

    assertEquals(
        "{\"displayPriceRaw\":10500,\"referencePriceRaw\":10000,"
            + "\"presentationStatus\":\"AVAILABLE\"}",
        captured.get());
    assertTrue(view.available());
    assertEquals(StatusV1.AVAILABLE, view.status());
    assertEquals(10_500L, view.displayPriceRaw());
    assertEquals(10_000L, view.referencePriceRaw());
    assertEquals(50_000L, view.changePpm());
    assertEquals(74, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_MARKET_RETURN_PRESENTATION);
  }

  @Test
  void missingHistoryUsesNullReferenceAndNeverReportsZeroReturn() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketReturnPresentationProjectionV1 projection =
        new StarsectorMarketReturnPresentationProjectionV1(
            request -> {
              captured.set(request);
              return projectedMissing(7_778L, "INSUFFICIENT_HISTORY");
            });

    ViewV1 view = projection.insufficientHistory(7_778L);

    assertEquals(
        "{\"displayPriceRaw\":7778,\"referencePriceRaw\":null,"
            + "\"presentationStatus\":\"INSUFFICIENT_HISTORY\"}",
        captured.get());
    assertFalse(view.available());
    assertEquals(StatusV1.INSUFFICIENT_HISTORY, view.status());
    assertEquals(Long.MIN_VALUE, view.referencePriceRaw());
    assertThrows(IllegalStateException.class, view::changePpm);
    ViewV1 unavailable =
        StarsectorMarketReturnPresentationProjectionV1.parseResponse(
            projectedMissing(7_778L, "HISTORY_UNAVAILABLE"));
    assertEquals(StatusV1.HISTORY_UNAVAILABLE, unavailable.status());
    assertFalse(unavailable.available());
    assertThrows(IllegalStateException.class, unavailable::changePpm);
  }

  @Test
  void rejectsMalformedNonCanonicalAndContradictoryResponses() {
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorMarketReturnPresentationProjectionV1.parseResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketReturnPresentationProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                    + "\"presentationStatus\":\"AVAILABLE\",\"displayPriceRaw\":10500,"
                    + "\"referencePriceRaw\":10000,\"changePpm\":50000,"
                    + "\"diagnosticCode\":null,\"extra\":true}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketReturnPresentationProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                    + "\"presentationStatus\":\"UNKNOWN\",\"displayPriceRaw\":10500,"
                    + "\"referencePriceRaw\":10000,\"changePpm\":50000,"
                    + "\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketReturnPresentationProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                    + "\"presentationStatus\":\"AVAILABLE\",\"displayPriceRaw\":10500,"
                    + "\"referencePriceRaw\":null,\"changePpm\":50000,"
                    + "\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketReturnPresentationProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
                    + "\"presentationStatus\":\"INSUFFICIENT_HISTORY\","
                    + "\"displayPriceRaw\":10500,\"referencePriceRaw\":null,"
                    + "\"changePpm\":0,\"diagnosticCode\":null}"));
  }

  @Test
  void exposesRustRejectionAndRejectsInconsistentFailurePayload() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorMarketReturnPresentationProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"presentationStatus\":null,\"displayPriceRaw\":null,"
                    + "\"referencePriceRaw\":null,\"changePpm\":null,"
                    + "\"diagnosticCode\":\"SXB-RETURN-PRESENTATION-INPUT\"}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketReturnPresentationProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"presentationStatus\":\"AVAILABLE\",\"displayPriceRaw\":null,"
                    + "\"referencePriceRaw\":null,\"changePpm\":null,"
                    + "\"diagnosticCode\":\"SXB-RETURN-PRESENTATION-INPUT\"}"));
  }

  private static String projectedAvailable(
      long displayPriceRaw, long referencePriceRaw, long changePpm) {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
        + "\"presentationStatus\":\"AVAILABLE\",\"displayPriceRaw\":"
        + displayPriceRaw
        + ",\"referencePriceRaw\":"
        + referencePriceRaw
        + ",\"changePpm\":"
        + changePpm
        + ",\"diagnosticCode\":null}";
  }

  private static String projectedMissing(long displayPriceRaw, String status) {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"presentationStatus\":\""
        + status
        + "\",\"displayPriceRaw\":"
        + displayPriceRaw
        + ",\"referencePriceRaw\":null,\"changePpm\":null,\"diagnosticCode\":null}";
  }
}
