/*
 * 职责：验证月度模拟股息端口的 ABI76 请求、DTO 映射和严格响应解析。
 * 边界：使用假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.market;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;

class StarsectorMonthlyDividendIncomeProjectionV1Test {
  @Test
  void serializesMapsAndMapsRustProjection() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMonthlyDividendIncomeProjectionV1 projection =
        new StarsectorMonthlyDividendIncomeProjectionV1(
            request -> {
              captured.set(request);
              return projectedResponse();
            });
    Map<String, Long> positions = new LinkedHashMap<String, Long>();
    positions.put("eq.long", 10_000L);
    positions.put("eq.short", -2_500L);
    Map<String, Price> marks = new LinkedHashMap<String, Price>();
    marks.put("eq.long", Price.ofRaw(10_000_000L));
    marks.put("eq.short", Price.ofRaw(8_000_000L));

    StarsectorMonthlyDividendIncomeProjectionV1.ProjectionV1 view =
        projection.project(positions, marks);

    assertEquals(
        "{\"signedUnits\":["
            + "{\"instrumentId\":\"eq.long\",\"signedUnits\":10000},"
            + "{\"instrumentId\":\"eq.short\",\"signedUnits\":-2500}],"
            + "\"cleanMarks\":["
            + "{\"instrumentId\":\"eq.long\",\"priceRaw\":10000000},"
            + "{\"instrumentId\":\"eq.short\",\"priceRaw\":8000000}],"
            + "\"monthlyYieldPpm\":null}",
        captured.get());
    assertEquals("monthly-dividend-value-yield-v1", view.policyVersion());
    assertEquals(1_000L, view.monthlyYieldPpm());
    assertEquals(Money.ofMinorUnits(100_000_000L), view.totalIncome());
    assertEquals(Money.ofMinorUnits(20_000_000L), view.totalUpkeep());
    assertEquals(Money.ofMinorUnits(80_000_000L), view.net());
    assertEquals(2, view.lines().size());
    assertFalse(view.lines().get(0).payable());
    assertTrue(view.lines().get(1).payable());
    assertEquals(Price.ofRaw(8_000_000L), view.lines().get(1).cleanMark());
    assertEquals(Money.ofMinorUnits(20_000_000L), view.lines().get(1).amount());
    assertEquals(76, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_MONTHLY_DIVIDEND_INCOME);
  }

  @Test
  void exposesStableRustRejection() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorMonthlyDividendIncomeProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"policyVersion\":null,\"monthlyYieldPpm\":null,"
                    + "\"lines\":[],\"totalIncomeMinorUnits\":null,"
                    + "\"totalUpkeepMinorUnits\":null,\"netMinorUnits\":null,"
                    + "\"diagnosticCode\":\"SXB-DIVIDEND-INCOME-MARK-MISSING\"}"));
  }

  @Test
  void rejectsMalformedUnsortedAndContradictoryResponses() {
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorMonthlyDividendIncomeProjectionV1.parseResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMonthlyDividendIncomeProjectionV1.parseResponse(
                projectedResponse().replace("\"payable\":true", "\"payable\":false")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMonthlyDividendIncomeProjectionV1.parseResponse(
                projectedResponse()
                    .replace("\"instrumentId\":\"eq.short\"", "\"instrumentId\":\"eq.long\"")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMonthlyDividendIncomeProjectionV1.parseResponse(
                projectedResponse().replace("\"diagnosticCode\":null", "\"extra\":true")));
  }

  private static String projectedResponse() {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\","
        + "\"policyVersion\":\"monthly-dividend-value-yield-v1\","
        + "\"monthlyYieldPpm\":1000,\"lines\":["
        + "{\"instrumentId\":\"eq.long\",\"signedUnits\":10000,"
        + "\"cleanMarkRaw\":10000000,\"amountMinorUnits\":100000000,"
        + "\"payable\":false},"
        + "{\"instrumentId\":\"eq.short\",\"signedUnits\":-2500,"
        + "\"cleanMarkRaw\":8000000,\"amountMinorUnits\":20000000,"
        + "\"payable\":true}],"
        + "\"totalIncomeMinorUnits\":100000000,"
        + "\"totalUpkeepMinorUnits\":20000000,"
        + "\"netMinorUnits\":80000000,\"diagnosticCode\":null}";
  }
}
