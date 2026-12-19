/*
 * 职责：验证 K 线交易摘要端口的 ABI82 请求、DTO 映射和严格响应解析。
 * 边界：使用纯值输入和假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartTradeSummaryV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.runtime.FillPositionEffectV1;

class StarsectorPriceChartTradeSummaryProjectionV1Test {
  @Test
  void serializesRawFillsAndParsesRustFifoSummary() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorPriceChartTradeSummaryProjectionV1 projection =
        new StarsectorPriceChartTradeSummaryProjectionV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"summaries\":["
                  + "{\"instrumentId\":\"equity\",\"closeFillId\":\"close-1\","
                  + "\"firstOpenFillId\":\"open-1\",\"shortPosition\":false,"
                  + "\"quantityUnits\":150,\"openPriceRaw\":10333,\"closePriceRaw\":15000,"
                  + "\"openDayId\":10,\"openTick\":0,\"closeDayId\":12,\"closeTick\":0,"
                  + "\"realizedPnlMinorUnits\":400000,\"costMinorUnits\":1549950}],"
                  + "\"diagnosticCode\":null}";
            });

    List<PriceChartTradeSummaryV1.SummaryV1> summaries =
        projection.project(
            "equity",
            Arrays.asList(
                input(
                    "open-1",
                    "equity",
                    OrderSide.BUY,
                    10L,
                    0L,
                    100L,
                    10_000L,
                    OptionalLong.of(0L),
                    FillPositionEffectV1.OPEN_LONG),
                input(
                    "close-1",
                    "equity",
                    OrderSide.SELL,
                    12L,
                    0L,
                    150L,
                    15_000L,
                    OptionalLong.of(400_000L),
                    FillPositionEffectV1.CLOSE_LONG)));

    assertEquals(
        "{\"instrumentId\":\"equity\",\"inputs\":["
            + "{\"fillId\":\"open-1\",\"instrumentId\":\"equity\",\"side\":\"BUY\","
            + "\"gameDay\":10,\"transactionTick\":0,\"quantityUnits\":100,"
            + "\"fillPriceRaw\":10000,\"realizedPnlMinorUnits\":0,\"effect\":\"OPEN_LONG\"},"
            + "{\"fillId\":\"close-1\",\"instrumentId\":\"equity\",\"side\":\"SELL\","
            + "\"gameDay\":12,\"transactionTick\":0,\"quantityUnits\":150,"
            + "\"fillPriceRaw\":15000,\"realizedPnlMinorUnits\":400000,"
            + "\"effect\":\"CLOSE_LONG\"}]}",
        captured.get());
    assertEquals(1, summaries.size());
    PriceChartTradeSummaryV1.SummaryV1 summary = summaries.get(0);
    assertEquals("close-1", summary.closeFillId());
    assertEquals("open-1", summary.firstOpenFillId());
    assertEquals(150L, summary.quantityUnits());
    assertEquals(10_333L, summary.openPriceRaw());
    assertTrue(summary.costMinorUnits().isPresent());
    assertEquals(1_549_950L, summary.costMinorUnits().getAsLong());
    assertEquals(82, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_PRICE_CHART_TRADE_SUMMARY);
  }

  @Test
  void serializesMissingPnlAndOverflowedCostAsNull() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorPriceChartTradeSummaryProjectionV1 projection =
        new StarsectorPriceChartTradeSummaryProjectionV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"summaries\":["
                  + "{\"instrumentId\":\"equity\",\"closeFillId\":\"close\","
                  + "\"firstOpenFillId\":\"open\",\"shortPosition\":true,"
                  + "\"quantityUnits\":9223372036854775807,"
                  + "\"openPriceRaw\":9223372036854775807,"
                  + "\"closePriceRaw\":1,\"openDayId\":20,\"openTick\":5,"
                  + "\"closeDayId\":21,\"closeTick\":7,"
                  + "\"realizedPnlMinorUnits\":-9223372036854775808,"
                  + "\"costMinorUnits\":null}],\"diagnosticCode\":null}";
            });

    List<PriceChartTradeSummaryV1.SummaryV1> summaries =
        projection.project(
            "equity",
            Collections.singletonList(
                input(
                    "open",
                    "equity",
                    OrderSide.SELL,
                    20L,
                    5L,
                    1L,
                    10L,
                    OptionalLong.empty(),
                    FillPositionEffectV1.OPEN_SHORT)));

    assertTrue(captured.get().contains("\"realizedPnlMinorUnits\":null"));
    assertTrue(summaries.get(0).shortPosition());
    assertFalse(summaries.get(0).costMinorUnits().isPresent());
    assertEquals(Long.MIN_VALUE, summaries.get(0).realizedPnlMinorUnits());
  }

  @Test
  void exposesRustRejectionAndRejectsMalformedResponses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorPriceChartTradeSummaryProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"summaries\":[],"
                    + "\"diagnosticCode\":\"SXB-TRADE-SUMMARY-QUANTITY\"}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorPriceChartTradeSummaryProjectionV1.parseResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPriceChartTradeSummaryProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"summaries\":["
                    + "{\"instrumentId\":\"equity\",\"closeFillId\":\"c\","
                    + "\"firstOpenFillId\":\"o\",\"shortPosition\":false,"
                    + "\"quantityUnits\":1,\"openPriceRaw\":1,\"closePriceRaw\":1,"
                    + "\"openDayId\":0,\"openTick\":0,\"closeDayId\":0,\"closeTick\":0,"
                    + "\"realizedPnlMinorUnits\":0,\"costMinorUnits\":0}],"
                    + "\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPriceChartTradeSummaryProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"summaries\":[],"
                    + "\"diagnosticCode\":null,\"extra\":true}"));
  }

  private static PriceChartTradeSummaryV1.InputV1 input(
      String fillId,
      String instrumentId,
      OrderSide side,
      long gameDay,
      long transactionTick,
      long quantityUnits,
      long fillPriceRaw,
      OptionalLong realizedPnlMinorUnits,
      FillPositionEffectV1 effect) {
    return new PriceChartTradeSummaryV1.InputV1(
        fillId,
        instrumentId,
        side,
        gameDay,
        transactionTick,
        quantityUnits,
        fillPriceRaw,
        realizedPnlMinorUnits,
        effect);
  }
}
