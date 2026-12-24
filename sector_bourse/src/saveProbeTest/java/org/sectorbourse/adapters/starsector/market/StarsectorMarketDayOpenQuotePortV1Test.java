/*
 * 职责：验证市场开日报价端口只转发 ABI104 typed 请求并校验具名 bid/ask。
 * 边界：使用内存 typed 调用替身，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.contracts.market.Price;
import sxb.protocol.GeneratedLiveOperationBindingsV1;
import sxb.protocol.LiveOperation;
import sxb.protocol.LiveStatus;
import sxb.protocol.ResponseEnvelopeV1T;
import sxb.protocol.SxbOp104CalculateMarketDayOpenQuoteRequestV1T;
import sxb.protocol.SxbOp104CalculateMarketDayOpenQuoteResultV1T;

class StarsectorMarketDayOpenQuotePortV1Test {
  @Test
  void forwardsClosedRequestAndParsesQuote() {
    AtomicReference<SxbOp104CalculateMarketDayOpenQuoteRequestV1T> captured =
        new AtomicReference<SxbOp104CalculateMarketDayOpenQuoteRequestV1T>();
    StarsectorMarketDayOpenQuotePortV1 port =
        new StarsectorMarketDayOpenQuotePortV1(
            request -> {
              captured.set(request);
              return success(99_500L, 100_500L);
            });

    StarsectorMarketDayOpenQuotePortV1.Quote quote = port.quote(Price.ofRaw(100_000L), 100L);

    assertEquals(99_500L, quote.bid().raw());
    assertEquals(100_500L, quote.ask().raw());
    assertEquals(100_000L, captured.get().getReferencePriceRaw());
    assertEquals(100L, captured.get().getSpreadBps());
    assertEquals(104, LiveOperation.CALCULATE_MARKET_DAY_OPEN_QUOTE);
  }

  @Test
  void rejectsInvalidAndMalformedResponses() {
    StarsectorMarketDayOpenQuotePortV1 invalid =
        new StarsectorMarketDayOpenQuotePortV1(
            request -> {
              ResponseEnvelopeV1T response =
                  GeneratedLiveOperationBindingsV1.response(
                      LiveOperation.CALCULATE_MARKET_DAY_OPEN_QUOTE,
                      LiveStatus.INVALID_INPUT,
                      null,
                      new SxbOp104CalculateMarketDayOpenQuoteResultV1T());
              response.setDiagnosticCode("SXB-DAY-OPEN-QUOTE-PRICE");
              return response;
            });
    IllegalArgumentException failure =
        assertThrows(
            IllegalArgumentException.class, () -> invalid.quote(Price.ofRaw(100_000L), 100L));
    assertEquals("SXB-DAY-OPEN-QUOTE-PRICE", failure.getMessage());

    StarsectorMarketDayOpenQuotePortV1 reversed =
        new StarsectorMarketDayOpenQuotePortV1(request -> success(100_001L, 100_000L));
    assertThrows(IllegalStateException.class, () -> reversed.quote(Price.ofRaw(100_000L), 100L));

    StarsectorMarketDayOpenQuotePortV1 missing =
        new StarsectorMarketDayOpenQuotePortV1(
            request ->
                GeneratedLiveOperationBindingsV1.response(
                    LiveOperation.CALCULATE_MARKET_DAY_OPEN_QUOTE,
                    LiveStatus.CALCULATED,
                    null,
                    new SxbOp104CalculateMarketDayOpenQuoteResultV1T()));
    assertThrows(IllegalStateException.class, () -> missing.quote(Price.ofRaw(100_000L), 100L));
  }

  private static ResponseEnvelopeV1T success(long bidRaw, long askRaw) {
    SxbOp104CalculateMarketDayOpenQuoteResultV1T result =
        new SxbOp104CalculateMarketDayOpenQuoteResultV1T();
    result.setHasBidPriceRaw(true);
    result.setBidPriceRaw(bidRaw);
    result.setHasAskPriceRaw(true);
    result.setAskPriceRaw(askRaw);
    return GeneratedLiveOperationBindingsV1.response(
        LiveOperation.CALCULATE_MARKET_DAY_OPEN_QUOTE, LiveStatus.CALCULATED, null, result);
  }
}
