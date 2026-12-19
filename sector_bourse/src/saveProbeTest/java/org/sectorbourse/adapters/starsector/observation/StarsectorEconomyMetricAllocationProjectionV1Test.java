/*
 * 职责：验证经济指标分摊端口的可选值序列化、严格解析和长度不变量。
 * 边界：使用假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.observation;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Arrays;
import java.util.List;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;

class StarsectorEconomyMetricAllocationProjectionV1Test {
  @Test
  void serializesOptionalValuesAndParsesStableAllocation() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorEconomyMetricAllocationProjectionV1 projection =
        new StarsectorEconomyMetricAllocationProjectionV1(
            request -> {
              captured.set(request);
              return allocated("4,3,3");
            });

    List<OptionalLong> result =
        projection.allocate(
            OptionalLong.of(10L),
            Arrays.asList(OptionalLong.of(0L), OptionalLong.of(0L), OptionalLong.of(0L)));

    assertEquals("{\"marketTotal\":10,\"industryValues\":[0,0,0]}", captured.get());
    assertEquals(
        Arrays.asList(OptionalLong.of(4L), OptionalLong.of(3L), OptionalLong.of(3L)), result);
    assertEquals(72, SectorBourseNativeBridge.LIVE_OPERATION_ALLOCATE_ECONOMY_METRIC);
  }

  @Test
  void preservesNullsAndRejectsInvalidMalformedOrResizedResponses() {
    assertEquals(
        Arrays.asList(
            OptionalLong.of(300L),
            OptionalLong.of(350L),
            OptionalLong.of(0L),
            OptionalLong.of(350L)),
        StarsectorEconomyMetricAllocationProjectionV1.parseResponse(allocated("300,350,0,350")));
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorEconomyMetricAllocationProjectionV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"industryValues\":[],"
                    + "\"diagnosticCode\":\"SXB-ECONOMY-ALLOCATION-OVERFLOW\"}"));
    String extra =
        allocated("1,null,3")
            .replace("\"industryValues\":[", "\"extra\":true,\"industryValues\":[");
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorEconomyMetricAllocationProjectionV1.parseResponse(extra));
    StarsectorEconomyMetricAllocationProjectionV1 mismatched =
        new StarsectorEconomyMetricAllocationProjectionV1(request -> allocated("1"));
    assertThrows(
        IllegalStateException.class,
        () ->
            mismatched.allocate(
                OptionalLong.of(10L), Arrays.asList(OptionalLong.of(0L), OptionalLong.of(0L))));
  }

  private static String allocated(String values) {
    return "{\"schemaVersion\":1,\"status\":\"ALLOCATED\",\"industryValues\":["
        + values
        + "],\"diagnosticCode\":null}";
  }
}
