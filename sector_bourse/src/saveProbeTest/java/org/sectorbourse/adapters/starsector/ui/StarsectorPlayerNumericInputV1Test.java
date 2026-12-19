/*
 * 职责：验证玩家数值输入端口的类别分派、严格响应解析和定点映射。
 * 边界：使用假原生响应，不加载 DLL、启动游戏或访问存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;

class StarsectorPlayerNumericInputV1Test {
  @Test
  void dispatchesAllNumericKindsAndMapsFixedPointResults() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorPlayerNumericInputV1 input =
        new StarsectorPlayerNumericInputV1(
            request -> {
              captured.set(request);
              if (request.contains("\"kind\":\"CREDITS\"")) {
                return parsed(1_000L);
              }
              if (request.contains("\"kind\":\"QUANTITY\"")) {
                return parsed(5_503_100L);
              }
              if (request.contains("\"kind\":\"PRICE\"")) {
                return parsed(12_345L);
              }
              return parsed(1_050L);
            });

    assertEquals(1_000L, input.parseCredits(" 1000 "));
    assertEquals("{\"kind\":\"CREDITS\",\"text\":\" 1000 \"}", captured.get());
    assertEquals(5_503_100L, input.parseQuantity("5503100"));
    assertEquals(12_345L, input.parsePrice("1.2345").raw());
    assertEquals(1_050, input.parsePercentBps("10.5"));
    assertEquals(71, SectorBourseNativeBridge.LIVE_OPERATION_PARSE_PLAYER_NUMERIC_INPUT);
  }

  @Test
  void rejectsInvalidAndMalformedResponses() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorPlayerNumericInputV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\","
                    + "\"longValue\":null,\"diagnosticCode\":\"SXB-NUMERIC-RANGE\"}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPlayerNumericInputV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PARSED\","
                    + "\"longValue\":null,\"diagnosticCode\":null}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorPlayerNumericInputV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"PARSED\","
                    + "\"longValue\":1,\"diagnosticCode\":null,\"extra\":true}"));
    assertThrows(
        IllegalStateException.class, () -> StarsectorPlayerNumericInputV1.parseResponse("{}"));
  }

  private static String parsed(long value) {
    return "{\"schemaVersion\":1,\"status\":\"PARSED\",\"longValue\":"
        + value
        + ",\"diagnosticCode\":null}";
  }
}
