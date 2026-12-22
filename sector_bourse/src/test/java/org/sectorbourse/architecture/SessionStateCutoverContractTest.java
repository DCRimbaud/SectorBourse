/*
 * 职责：以源码结构门禁固定 B07 的静态状态边界，防止设置缓存与会话字段回流到进程级。
 * 边界：只读取本仓当前源码文本，不替代 Rust/Java 行为测试，也不接触游戏、存档或私有文档。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.architecture;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

class SessionStateCutoverContractTest {
  private static final Path PROJECT_ROOT = Paths.get(".").toAbsolutePath().normalize();
  private static final String ADAPTER =
      "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/";

  @Test
  void mutableSettingsAndCatalogCachesBelongToCampaignSession() throws Exception {
    String settings = read(ADAPTER + "settings/LunaSettingsBridge.java");
    assertFalse(settings.contains("CACHE_LOCK"));
    assertFalse(settings.contains("cachedPath"));
    assertFalse(settings.contains("cachedMerged"));
    assertTrue(settings.contains("public static final class CacheV1"));

    String catalog = read(ADAPTER + "settings/CompanyCatalogSettings.java");
    assertFalse(catalog.contains("private static volatile CompanyCatalogV1 cached"));
    assertTrue(catalog.contains("public static final class CacheV1"));

    String registrar = read(ADAPTER + "settings/LunaSettingsRegistrar.java");
    assertFalse(registrar.contains("private static volatile boolean registered"));

    String localization = read(ADAPTER + "ui/TerminalLocalization.java");
    assertFalse(localization.contains("cachedCatalog"));

    String plugin = read(ADAPTER + "SectorBourseModPlugin.java");
    assertTrue(plugin.contains("session.settingsCache.close();"));
    assertTrue(plugin.contains("session.companyCatalogCache.close();"));
    assertTrue(plugin.contains("currentCampaignSettingsCache()"));
    assertTrue(plugin.contains("currentCampaignCompanyCatalogCache()"));

    String session = read(ADAPTER + "StarsectorCampaignSessionV1.java");
    assertTrue(session.contains("new LunaSettingsBridge.CacheV1()"));
    assertTrue(session.contains("new CompanyCatalogSettings.CacheV1()"));
  }

  @Test
  void hostErrorIdHasNoProcessCounterAndLoggerBoundaryIsFaultIsolated() throws Exception {
    String errorContract = read(ADAPTER + "nativebridge/LiveRuntimeErrorContractV1.java");
    assertFalse(errorContract.contains("hostCounter"));
    assertFalse(errorContract.contains("HOST_COUNTER_LOCK"));
    assertTrue(errorContract.contains("UUID.randomUUID()"));

    String diagnostics = read(ADAPTER + "diagnostics/SectorBourseDiagnosticLog.java");
    assertFalse(diagnostics.contains("logger.warn("));
    assertFalse(diagnostics.contains("logger.info("));
    assertTrue(diagnostics.contains("StarsectorHostLogBoundaryV1.warn("));
    assertTrue(diagnostics.contains("StarsectorHostLogBoundaryV1.info("));

    String boundary = read(ADAPTER + "diagnostics/StarsectorHostLogBoundaryV1.java");
    assertTrue(boundary.contains("catch (Throwable failure)"));
    assertTrue(boundary.contains("StackOverflowError"));
    assertTrue(boundary.contains("diagnostics.recordHostLogFailure()"));
  }

  @Test
  void configSnapshotsArePerControllerAndDrawingThemeIsResetAtSessionBoundaries() throws Exception {
    String plugin = read(ADAPTER + "SectorBourseModPlugin.java");
    assertFalse(plugin.contains("STOCK_ONLY_PRODUCT_SCOPE ="));
    assertTrue(plugin.contains("UiTheme.resetActiveDirectionConvention();"));

    String controller = read(ADAPTER + "ui/TradingTerminalSessionController.java");
    assertFalse(controller.contains("static final boolean STOCK_ONLY_PRODUCT_SCOPE"));
    assertTrue(controller.contains("final boolean stockOnlyProductScope;"));
    assertTrue(
        controller.contains("this.stockOnlyProductScope = StockOnlyProductScopeV1.enabled();"));

    String theme = read(ADAPTER + "ui/framework/UiTheme.java");
    assertTrue(theme.contains("private static volatile UiTheme active"));
    assertTrue(theme.contains("纯绘制方向色例外"));

    String nativeTransport = read(ADAPTER + "nativebridge/SectorBourseNativeBridge.java");
    assertTrue(nativeTransport.contains("PriceChartCalculationTransportV1.bind("));
    assertTrue(nativeTransport.contains("DiagnosticCommandV1.bindNativeTransport("));
    String[] statelessTransports = {
      "diagnostics/DiagnosticCommandV1.java",
      "../modules/participant/ParticipantMarketBootstrapTransportV1.java",
      "../ui/PriceChartCalculationTransportV1.java",
      "../ui/PriceChartProjectionTransportV1.java"
    };
    for (String relative : statelessTransports) {
      String source =
          read(
              relative.startsWith("../")
                  ? "src/main/java/org/sectorbourse/" + relative.substring(3)
                  : "src/main/java/org/sectorbourse/" + relative);
      assertTrue(source.contains("private static volatile UnaryOperator<String> nativeCall;"));
      assertFalse(source.contains("StarsectorCampaignSession"));
    }
  }

  @Test
  void rustPendingResponseSlotClearsOnNewRequest() throws Exception {
    String bridge = read("rust/crates/sxb-abi/src/buffer_bridge.rs");
    assertTrue(bridge.contains("pub(crate) fn clear_pending_live_response(owner: ThreadId)"));
    String dispatch = read("rust/crates/sxb-abi/src/lib.rs");
    assertTrue(dispatch.contains("buffer_bridge::clear_pending_live_response(owner);"));
  }

  @Test
  void productionDiagnosticsUseSessionScopedAbiAndRemoveLatestFileBypass() throws Exception {
    String bridge = read(ADAPTER + "nativebridge/SectorBourseNativeBridge.java");
    assertTrue(bridge.contains("LIVE_OPERATION_OPEN_DIAGNOSTIC_SESSION = 144"));
    assertTrue(bridge.contains("LIVE_OPERATION_CAPTURE_DIAGNOSTIC_INCIDENT = 145"));
    assertTrue(bridge.contains("LIVE_OPERATION_FLUSH_DIAGNOSTIC_SESSION = 146"));
    assertTrue(bridge.contains("LIVE_OPERATION_CLOSE_DIAGNOSTIC_SESSION = 147"));
    assertTrue(bridge.contains("openDiagnosticSession(String requestJson)"));
    assertTrue(bridge.contains("captureDiagnosticIncident("));

    String protocol = read(ADAPTER + "nativebridge/LiveOperationProtocolV1.java");
    assertTrue(protocol.contains("diagnosticSessionHandleId"));
    String transport = read(ADAPTER + "nativebridge/LiveOperationTransportV1.java");
    assertTrue(transport.contains("coordinator.diagnosticSessionHandleId()"));
    String bundle = read(ADAPTER + "ui/TerminalUiDiagnosticBundle.java");
    assertFalse(bundle.contains("latest-issue.json"));
    assertFalse(bundle.contains("writeTextFileToCommon"));
    assertTrue(bundle.contains("captureManualExport("));
    String uiLog = read(ADAPTER + "ui/TerminalUiRuntimeLog.java");
    assertFalse(uiLog.contains("ui-runtime.log"));
    assertFalse(uiLog.contains("writeTextFileToCommon"));
    assertTrue(uiLog.contains("campaignDiagnostics.appendUiLog("));
    String diagnostics = read(ADAPTER + "diagnostics/StarsectorCampaignDiagnosticsV1.java");
    assertTrue(diagnostics.contains("StarsectorDiagnosticIncidentSessionV1.open("));
    assertTrue(diagnostics.contains("captureUiWarning("));
    assertTrue(diagnostics.contains("captureManualExport("));
    String plugin = read(ADAPTER + "SectorBourseModPlugin.java");
    assertTrue(plugin.contains("session.diagnostics.diagnosticSessionHandleId()"));
    assertTrue(plugin.contains("captureSaveFailure("));
  }

  private static String read(String relative) throws IOException {
    return new String(Files.readAllBytes(PROJECT_ROOT.resolve(relative)), StandardCharsets.UTF_8);
  }
}
