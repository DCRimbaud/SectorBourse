/*
 * 职责：验证市场开日报价端口只转发 ABI104 请求并严格解析 bid/ask。
 * 边界：使用内存调用替身，不加载 DLL、启动游戏或访问存档。
 * 最近修改：2026-12-19。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.market.Price;

class StarsectorMarketDayOpenQuotePortV1Test {
  @Test
  void forwardsClosedRequestAndParsesQuote() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketDayOpenQuotePortV1 port =
        new StarsectorMarketDayOpenQuotePortV1(
            request -> {
              captured.set(request);
              return success(99_500L, 100_500L);
            });

    StarsectorMarketDayOpenQuotePortV1.Quote quote = port.quote(Price.ofRaw(100_000L), 100L);

    assertEquals(99_500L, quote.bid().raw());
    assertEquals(100_500L, quote.ask().raw());
    assertEquals("{\"referencePriceRaw\":100000,\"spreadBps\":100}", captured.get());
    assertEquals(104, SectorBourseNativeBridge.LIVE_OPERATION_CALCULATE_MARKET_DAY_OPEN_QUOTE);
  }

  @Test
  void rejectsInvalidAndMalformedResponses() {
    StarsectorMarketDayOpenQuotePortV1 invalid =
        new StarsectorMarketDayOpenQuotePortV1(
            request ->
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"bidPriceRaw\":null,\"askPriceRaw\":null,"
                    + "\"diagnosticCode\":\"SXB-DAY-OPEN-QUOTE-PRICE\"}");
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class, () -> invalid.quote(Price.ofRaw(100_000L), 100L));
    assertEquals("SXB-DAY-OPEN-QUOTE-PRICE", failure.getMessage());

    StarsectorMarketDayOpenQuotePortV1 reversed =
        new StarsectorMarketDayOpenQuotePortV1(request -> success(100_001L, 100_000L));
    assertThrows(IllegalStateException.class, () -> reversed.quote(Price.ofRaw(100_000L), 100L));
    assertThrows(
        IllegalStateException.class, () -> StarsectorMarketDayOpenQuotePortV1.parseResponse("{}"));
  }

  private static String success(long bidRaw, long askRaw) {
    return "{\"schemaVersion\":1,\"status\":\"CALCULATED\",\"bidPriceRaw\":"
        + bidRaw
        + ",\"askPriceRaw\":"
        + askRaw
        + ",\"diagnosticCode\":null}";
  }
}
