/*
 * 测试职责：锁定插件公司目录迁移入口只返回 unavailable 预览/失败结果，并固定终端接线与预览同树边界。
 * 边界：只检查源码契约和资源接线，不启动游戏、不访问真实存档或运行 GL/字体。
 * 最近修改：2026-12-20。
 */
package org.sectorbourse.integration;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

class CompanyCatalogMigrationUiContractTest {
  private static final Path PROJECT_ROOT = Paths.get(".").toAbsolutePath().normalize();
  private static final String UI_ROOT =
      "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/";
  private static final String PREVIEW_ROOT = "tools/ui_preview/org/sectorbourse/preview/";

  @Test
  void pluginExposesUnavailablePreviewAndFailureWithoutLegacyMigrationPath() throws IOException {
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    String preview = methodBody(plugin, "previewCompanyCatalogMigrationForUi(String locale) {");
    String confirm =
        methodBody(plugin, "confirmCompanyCatalogMigrationForUi(String confirmationToken) {");
    String previewProjection = methodBody(plugin, "unavailableCompanyCatalogMigrationPreview() {");
    String failure = methodBody(plugin, "CompanyCatalogMigrationUiPort.FailureV1 failure) {");

    assertTrue(preview.contains("Objects.requireNonNull(locale, \"locale\")"));
    assertTrue(preview.contains("return unavailableCompanyCatalogMigrationPreview();"));
    assertFalse(preview.contains("StateStore"));
    assertFalse(preview.contains("apply"));
    assertTrue(previewProjection.contains("CompanyCatalogMigrationUiPort.StateV1.UNAVAILABLE"));
    assertTrue(previewProjection.contains("CompanyCatalogMigrationUiPort.BlockReasonV1.NONE"));
    assertTrue(previewProjection.contains("\"\","));
    assertTrue(
        previewProjection.contains(
            "java.util.Collections.<CompanyCatalogMigrationUiPort.TargetCompanyV1>emptyList()"));
    assertTrue(
        confirm.contains("Objects.requireNonNull(confirmationToken, \"confirmationToken\")"));
    assertTrue(
        confirm.contains(
            "companyCatalogMigrationFailure("
                + "CompanyCatalogMigrationUiPort.FailureV1.UNAVAILABLE)"));
    assertTrue(failure.contains("new CompanyCatalogMigrationUiPort.ResultV1("));
    assertTrue(failure.contains("false, hasWritableRuntimeSession(), failure, 0, 0"));
    assertFalse(plugin.contains("CompanyCatalogIdentityMigrationTransactionV1"));
    assertFalse(plugin.contains("CompanyCatalogMigrationUiLogic"));
    assertFalse(plugin.contains("applyWithRustRekey("));
    assertFalse(plugin.contains("previewPending("));
    assertFalse(plugin.contains("inspectPlan("));
  }

  @Test
  void terminalExposesRetainedPreviewConfirmAndFailureStates() throws IOException {
    String dialog = read(UI_ROOT + "TradingTerminalDialogPlugin.java");
    String launcher = read(UI_ROOT + "TradingTerminalLauncher.java");
    String inputCapture = methodBody(dialog, "private void processInputEvents(");

    assertTrue(launcher.contains("new CompanyCatalogMigrationUiPort()"));
    assertTrue(launcher.contains("SectorBourseModPlugin.previewCompanyCatalogMigrationForUi("));
    assertTrue(launcher.contains("SectorBourseModPlugin.confirmCompanyCatalogMigrationForUi("));
    assertTrue(dialog.contains("new TradingOverlayPanelV1("));
    assertTrue(dialog.contains("rebuildCompanyCatalogMigrationOverlay(width, height);"));
    assertTrue(dialog.contains("companyCatalogMigrationFormContent()"));
    assertTrue(dialog.contains("companyCatalogMigrationActions()"));
    assertTrue(dialog.contains("TradingFormContentV1.row("));
    assertTrue(dialog.contains("companyCatalogMigrationFailureText("));
    assertTrue(dialog.contains("case SAVE_NOT_CONFIRMED:"));
    assertTrue(dialog.contains("case RUNTIME_NOT_RESTORED:"));
    assertTrue(dialog.contains("OPTION_COMPANY_MIGRATION_REFRESH"));
    assertTrue(dialog.contains("new ContextHeaderContentV1.ActionV1("));
    assertTrue(dialog.contains("diagnosticsSidePanelContent()"));
    assertTrue(
        inputCapture.indexOf("if (session.companyCatalogMigrationModalOpen)")
            < inputCapture.indexOf("if (session.numericInputTarget != null)"));
    assertTrue(inputCapture.contains("session::closeCompanyCatalogMigrationModal"));
    assertTrue(dialog.contains("ModalInputCaptureV1.captureResidual(events)"));
  }

  @Test
  void previewConsumesSameRetainedModalTree() throws IOException {
    String preview = read(PREVIEW_ROOT + "PreviewCompanyCatalogMigrationV1.java");
    String workstation = read(PREVIEW_ROOT + "TradingWorkstationPreview.java");

    assertTrue(preview.contains("new TradingOverlayPanelV1("));
    assertTrue(preview.contains("new TradingFormContentV1("));
    assertTrue(preview.contains("new TradingModalScrimV1()"));
    assertTrue(preview.contains("new UiRoot("));
    assertTrue(preview.contains("UiLayerKindV1.MODAL"));
    assertFalse(preview.contains(".drawString("));
    assertFalse(preview.contains(".drawLine("));
    assertTrue(workstation.contains("PreviewCompanyCatalogMigrationV1.draw("));
    assertTrue(workstation.contains("COMPANY_MIGRATION_BLOCKED"));
    assertTrue(workstation.contains("COMPANY_MIGRATION_FAILED"));
  }

  private static String methodBody(String source, String marker) {
    int start = source.indexOf(marker);
    assertTrue(start >= 0, "missing marker: " + marker);
    int brace = source.indexOf('{', start);
    int depth = 0;
    for (int index = brace; index < source.length(); index++) {
      char value = source.charAt(index);
      if (value == '{') {
        depth++;
      } else if (value == '}' && --depth == 0) {
        return source.substring(brace, index + 1);
      }
    }
    throw new AssertionError("unterminated method: " + marker);
  }

  private static String read(String relativePath) throws IOException {
    String source =
        new String(Files.readAllBytes(PROJECT_ROOT.resolve(relativePath)), StandardCharsets.UTF_8);
    if (relativePath.endsWith("TradingTerminalDialogPlugin.java")) {
      String controllerPath =
          relativePath.replace(
              "TradingTerminalDialogPlugin.java", "TradingTerminalSessionController.java");
      source +=
          "\n"
              + new String(
                  Files.readAllBytes(PROJECT_ROOT.resolve(controllerPath)), StandardCharsets.UTF_8);
    }
    return source;
  }
}
