/*
 * 测试职责：锁定公司目录人工迁移的加载顺序、确认口令、共享 retained Modal 与预览同树边界。
 * 边界：只检查源码契约和资源接线，不启动游戏、不访问真实存档或运行 GL/字体。
 * 最近修改：2026-12-16。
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
  void loadDefersPendingMigrationUntilPlayerConfirmation() throws IOException {
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    int branch = plugin.indexOf("Legacy company catalog migration requires manual confirmation");
    int restoreEnd = plugin.indexOf("previewCompanyCatalogMigrationForUi(String locale)");

    assertTrue(branch > 0);
    assertTrue(restoreEnd > branch);
    String gate = plugin.substring(branch, restoreEnd);
    assertTrue(gate.contains("return;"));
    assertFalse(gate.contains("applyWithRustRekey("));
    assertTrue(plugin.contains("previewCompanyCatalogMigrationForUi(String locale)"));
    assertTrue(plugin.contains("confirmCompanyCatalogMigrationForUi(String confirmationToken)"));
    assertTrue(plugin.contains("CompanyCatalogMigrationUiLogic.inspectPlan("));
    assertTrue(plugin.contains("company-catalog-v39-manual-upgrade"));
    assertTrue(plugin.contains("CompanyCatalogIdentityMigrationTransactionV1.applyWithRustRekey("));
    assertTrue(plugin.contains("new StarsectorCompanyCatalogRustRekeyPortV1()"));
    assertTrue(plugin.contains("CompanyCatalogLifecycleMigrationV1.PortV1 lifecycleMigrationPort"));
    assertTrue(
        plugin.contains("StarsectorRuntimeCompositionIdentityPortV1 runtimeCompositionPort"));
    assertTrue(plugin.contains("runtimeCompositionPort);"));
    assertTrue(plugin.contains("runtimeReady = hasWritableRuntimeSession()"));
    assertTrue(plugin.indexOf("previewPending(") < plugin.indexOf("upgradeIfNeeded("));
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
        inputCapture.indexOf("if (companyCatalogMigrationModalOpen)")
            < inputCapture.indexOf("if (numericInputTarget != null)"));
    assertTrue(inputCapture.contains("this::closeCompanyCatalogMigrationModal"));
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
    return new String(
        Files.readAllBytes(PROJECT_ROOT.resolve(relativePath)), StandardCharsets.UTF_8);
  }
}
