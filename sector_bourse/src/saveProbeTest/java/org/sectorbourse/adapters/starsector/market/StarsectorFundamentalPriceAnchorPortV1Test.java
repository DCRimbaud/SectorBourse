/*
 * 职责：验证基本面价格锚端口只转发 Rust 请求并严格解析版本化数值响应。
 * 边界：使用内存调用替身，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.market.Price;

class StarsectorFundamentalPriceAnchorPortV1Test {
  @Test
  void defaultPathOmitsCustomRateAndParsesRustPrice() {
    AtomicReference<String> request = new AtomicReference<String>("");
    StarsectorFundamentalPriceAnchorPortV1 port =
        new StarsectorFundamentalPriceAnchorPortV1(
            source -> {
              request.set(source);
              return success(105L, 50_000L);
            });

    Price result = port.convergeTowardAnchor(Price.ofRaw(100L), Price.ofRaw(200L));

    assertEquals(105L, result.raw());
    assertEquals("{\"observedPriceRaw\":100,\"fundamentalPriceRaw\":200}", request.get());
    assertEquals(58, SectorBourseNativeBridge.LIVE_OPERATION_CONVERGE_FUNDAMENTAL_PRICE);
  }

  @Test
  void customRateIsForwardedAndRustInvalidInputMapsToIllegalArgument() {
    AtomicReference<String> request = new AtomicReference<String>("");
    StarsectorFundamentalPriceAnchorPortV1 port =
        new StarsectorFundamentalPriceAnchorPortV1(
            source -> {
              request.set(source);
              return "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                  + "\"priceRaw\":null,\"appliedConvergencePpm\":null,"
                  + "\"diagnosticCode\":\"SXB-ANCHOR-CONVERGENCE\"}";
            });

    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class,
            () -> port.converge(Price.ofRaw(100L), Price.ofRaw(200L), 0L));

    assertEquals("SXB-ANCHOR-CONVERGENCE", failure.getMessage());
    assertTrue(request.get().contains("\"convergencePpm\":0"));
    assertFalse(request.get().contains("\"operationId\""));
  }

  @Test
  void malformedOrUnknownSuccessPayloadFailsClosed() {
    StarsectorFundamentalPriceAnchorPortV1 malformed =
        new StarsectorFundamentalPriceAnchorPortV1(source -> "{}");
    assertThrows(
        IllegalStateException.class,
        () -> malformed.convergeTowardAnchor(Price.ofRaw(100L), Price.ofRaw(200L)));

    StarsectorFundamentalPriceAnchorPortV1 wrongRate =
        new StarsectorFundamentalPriceAnchorPortV1(source -> success(105L, 0L));
    assertThrows(
        IllegalStateException.class,
        () -> wrongRate.convergeTowardAnchor(Price.ofRaw(100L), Price.ofRaw(200L)));
  }

  private static String success(long priceRaw, long convergencePpm) {
    return "{\"schemaVersion\":1,\"status\":\"CONVERGED\",\"priceRaw\":"
        + priceRaw
        + ",\"appliedConvergencePpm\":"
        + convergencePpm
        + ",\"diagnosticCode\":null}";
  }
}
