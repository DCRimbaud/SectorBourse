/*
 * 职责：验证显示配置端口 ABI84 请求、DTO 映射、warning 透传和严格 fail-closed。
 * 边界：使用纯 JSON 与假原生响应，不读取 LunaLib、游戏进程、文件或存档。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.sectorbourse.adapters.starsector.nativebridge.SectorBourseNativeBridge;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.PriceDirectionColorConvention;

class StarsectorTerminalDisplaySettingsResolverV1Test {
  @Test
  void serializesMergedSettingsAndMapsResolvedDtoAndWarnings() {
    AtomicReference<String> captured = new AtomicReference<String>();
    StarsectorTerminalDisplaySettingsResolverV1 resolver =
        new StarsectorTerminalDisplaySettingsResolverV1(
            request -> {
              captured.set(request);
              return "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"settings\":{"
                  + "\"abbreviateLargeCreditAmounts\":true,"
                  + "\"directionColorConvention\":\"CHINESE\","
                  + "\"visibleOrderLimit\":5,\"visibleFillLimit\":5,"
                  + "\"visibleMarketLimit\":8,\"visibleIndustryLimit\":16,"
                  + "\"industryNamesPerMarketLimit\":4,"
                  + "\"showEconomyPreview\":true,"
                  + "\"showParticipantAttribution\":false,"
                  + "\"showDiagnosticsWorkspace\":true,"
                  + "\"initialWorkspace\":\"instrument\","
                  + "\"uiLoggingEnabled\":true,\"uiLoggingDetailed\":true,"
                  + "\"reduceMotion\":true},"
                  + "\"warnings\":[\"INVALID_VISIBLE_ORDER_LIMIT\"],"
                  + "\"diagnosticCode\":null}";
            });

    StarsectorTerminalDisplaySettingsResolverV1.ResolutionV1 result =
        resolver.resolve("{\"display\":{\"visibleOrderLimit\":12}}");
    TerminalDisplaySettingsV1 settings = result.settings();

    assertEquals("{\"settings\":{\"display\":{\"visibleOrderLimit\":12}}}", captured.get());
    assertTrue(settings.abbreviateLargeCreditAmounts());
    assertEquals(PriceDirectionColorConvention.CHINESE, settings.directionColorConvention());
    assertEquals(5, settings.visibleOrderLimit());
    assertEquals(8, settings.visibleMarketLimit());
    assertFalse(settings.showParticipantAttribution());
    assertEquals(WorkspaceId.INSTRUMENT, settings.initialWorkspace());
    assertTrue(settings.uiLoggingDetailed());
    assertTrue(settings.reduceMotion());
    assertEquals(Arrays.asList("INVALID_VISIBLE_ORDER_LIMIT"), result.warnings());
    assertEquals(84, SectorBourseNativeBridge.LIVE_OPERATION_RESOLVE_TERMINAL_DISPLAY_SETTINGS);
  }

  @Test
  void exposesRustRejectionAndRejectsMalformedOrUnknownFields() {
    assertThrows(
        IllegalArgumentException.class,
        () ->
            StarsectorTerminalDisplaySettingsResolverV1.parseResponse(
                "{\"schemaVersion\":1,\"status\":\"INVALID_INPUT\",\"settings\":null,"
                    + "\"warnings\":[],"
                    + "\"diagnosticCode\":\"SXB-DISPLAY-SETTINGS-REQUEST\"}"));
    assertThrows(
        IllegalStateException.class,
        () -> StarsectorTerminalDisplaySettingsResolverV1.parseResponse("{}"));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorTerminalDisplaySettingsResolverV1.parseResponse(
                validResponse("\"UNKNOWN\"")));
    assertThrows(
        IllegalStateException.class,
        () ->
            StarsectorTerminalDisplaySettingsResolverV1.parseResponse(
                validResponse("\"CHINESE\"").replace("\"instrument\"", "\"unknown\"")));
  }

  private static String validResponse(String direction) {
    return "{\"schemaVersion\":1,\"status\":\"RESOLVED\",\"settings\":{"
        + "\"abbreviateLargeCreditAmounts\":true,"
        + "\"directionColorConvention\":"
        + direction
        + ",\"visibleOrderLimit\":5,\"visibleFillLimit\":5,"
        + "\"visibleMarketLimit\":8,\"visibleIndustryLimit\":16,"
        + "\"industryNamesPerMarketLimit\":4,"
        + "\"showEconomyPreview\":true,"
        + "\"showParticipantAttribution\":true,"
        + "\"showDiagnosticsWorkspace\":true,"
        + "\"initialWorkspace\":\"instrument\","
        + "\"uiLoggingEnabled\":true,\"uiLoggingDetailed\":false,"
        + "\"reduceMotion\":false},\"warnings\":[],\"diagnosticCode\":null}";
  }
}
