/*
 * 职责：验证涨跌配色端口的 JSON 转义、结果映射和 fail-closed 协议检查。
 * 边界：使用内存调用替身，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

class StarsectorPriceDirectionColorConventionPortV1Test {
  @Test
  void forwardsEscapedSettingAndParsesRustConvention() {
    AtomicReference<String> request = new AtomicReference<String>("");
    StarsectorPriceDirectionColorConventionPortV1 port =
        new StarsectorPriceDirectionColorConventionPortV1(
            source -> {
              request.set(source);
              return response("PARSED", "CHINESE", null);
            });

    PriceDirectionColorConvention convention = port.parse("red_up_green_down\"");

    assertEquals(PriceDirectionColorConvention.CHINESE, convention);
    assertTrue(request.get().contains("red_up_green_down\\\""));
    assertEquals(
        62, SectorBourseNativeBridge.LIVE_OPERATION_PARSE_PRICE_DIRECTION_COLOR_CONVENTION);
  }

  @Test
  void missingValueAndContractConstantsRemainStable() {
    AtomicReference<String> request = new AtomicReference<String>("");
    StarsectorPriceDirectionColorConventionPortV1 port =
        new StarsectorPriceDirectionColorConventionPortV1(
            source -> {
              request.set(source);
              return response("PARSED", "INTERNATIONAL", null);
            });
    assertEquals(PriceDirectionColorConvention.INTERNATIONAL, port.parse(null));
    assertEquals("{\"value\":null}", request.get());
    assertEquals("AUTO", PriceDirectionColorConvention.AUTO.name());
  }

  @Test
  void invalidOrUnknownResponseFailsClosed() {
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPriceDirectionColorConventionPortV1.parseResponse(
                response("INVALID_INPUT", "", "SXB-COLOR-REQUEST")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPriceDirectionColorConventionPortV1.parseResponse(
                response("PARSED", "UNKNOWN", null)));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorPriceDirectionColorConventionPortV1.parseResponse("{}"));
  }

  private static String response(String status, String convention, String diagnostic) {
    return "{\"schemaVersion\":1,\"status\":\""
        + status
        + "\",\"convention\":\""
        + convention
        + "\",\"diagnosticCode\":"
        + (diagnostic == null ? "null" : "\"" + diagnostic + "\"")
        + "}";
  }
}
