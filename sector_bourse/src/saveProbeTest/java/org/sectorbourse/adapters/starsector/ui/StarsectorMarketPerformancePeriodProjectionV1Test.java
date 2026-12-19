/*
 * 职责：验证行情周期预算端口的枚举序列化、严格响应解析和范围检查。
 * 边界：使用假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.ui.MarketPerformancePeriodV1;

class StarsectorMarketPerformancePeriodProjectionV1Test {
  @Test
  void serializesPeriodAndParsesProjectedBudget() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketPerformancePeriodProjectionV1 projection =
        new StarsectorMarketPerformancePeriodProjectionV1(
            request -> {
              captured.set(request);
              return projected(366L);
            });

    assertEquals(366, projection.historySampleLimit(MarketPerformancePeriodV1.YEAR));
    assertEquals("{\"period\":\"YEAR\"}", captured.get());
    assertEquals(73, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD);
  }

  @Test
  void rejectsInvalidMalformedAndOverflowingResponses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorMarketPerformancePeriodProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"historySampleLimit\":null,"
                    + "\"diagnosticCode\":\"SXB-PERIOD-UNKNOWN\"}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorMarketPerformancePeriodProjectionV1.parseResponse(projected(0L)));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketPerformancePeriodProjectionV1.parseResponse(
                projected((long) Integer.MAX_VALUE + 1L)));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorMarketPerformancePeriodProjectionV1.parseResponse("{}"));
  }

  private static String projected(long limit) {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"historySampleLimit\":"
        + limit
        + ",\"diagnosticCode\":null}";
  }
}
