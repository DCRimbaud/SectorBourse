/*
 * 职责：验证行情周期配置端口的枚举序列化、严格响应解析和窗口/预算范围检查。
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
  void serializesPeriodAndParsesProjectedWindowAndBudget() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorMarketPerformancePeriodProjectionV1 projection =
        new StarsectorMarketPerformancePeriodProjectionV1(
            request -> {
              captured.set(request);
              return projected(365L, 366L);
            });

    StarsectorMarketPerformancePeriodProjectionV1.ProfileV1 profile =
        projection.profile(MarketPerformancePeriodV1.YEAR);
    assertEquals(365, profile.lookbackDays());
    assertEquals(366, profile.historySampleLimit());
    assertEquals("{\"period\":\"YEAR\"}", captured.get());
    assertEquals(73, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD);
    assertEquals(
        142, SectorBourseNativeBridge.LIVE_OPERATION_PROJECT_MARKET_PERFORMANCE_PERIOD_PROFILE);
  }

  @Test
  void rejectsInvalidMalformedAndOverflowingResponses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorMarketPerformancePeriodProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"lookbackDays\":null,"
                    + "\"historySampleLimit\":null,"
                    + "\"diagnosticCode\":\"SXB-PERIOD-UNKNOWN\"}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorMarketPerformancePeriodProjectionV1.parseResponse(projected(0L, 366L)));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorMarketPerformancePeriodProjectionV1.parseResponse(projected(365L, 365L)));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorMarketPerformancePeriodProjectionV1.parseResponse(
                projected(365L, (long) Integer.MAX_VALUE + 1L)));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorMarketPerformancePeriodProjectionV1.parseResponse("{}"));
  }

  private static String projected(long lookback, long limit) {
    return "{\"schemaVersion\":1,\"status\":\"PROJECTED\",\"lookbackDays\":"
        + lookback
        + ",\"historySampleLimit\":"
        + limit
        + ",\"diagnosticCode\":null}";
  }
}
