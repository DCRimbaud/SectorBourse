/*
 * 职责：静态验证分红 UI 的 read/write 分离、claimId-only 支付和中英资源覆盖。
 * 边界：只读取源码和本地化 JSON，不启动游戏。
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

class DividendUiContractTest {
  private static final Path ROOT = Paths.get(".").toAbsolutePath().normalize();
  private static final String UI =
      "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/";

  @Test
  void paymentPortAcceptsOnlyClaimId() throws IOException {
    String port = read(UI + "DividendPaymentUiCommandPort.java");
    String provider = read(UI + "StarsectorDividendUiProvider.java");

    assertTrue(port.contains("DividendPaymentUiResultV1 settle(String claimId)"));
    assertFalse(port.contains("settle(String claimId, long"));
    assertTrue(provider.contains("settleDividendPayment(checkedClaimId)"));
    assertFalse(provider.contains("settleDividendPayment(checkedClaimId, "));
    assertTrue(provider.contains("StarsectorDividendUiViewProjectionV1.INSTANCE.project("));
    assertFalse(provider.contains("mapActionStatus("));
  }

  @Test
  void presenterHasExplicitEmptyStatesAndDoesNotExposeInternalIds() throws IOException {
    String presenter = read(UI + "DividendUiPresenterV1.java");

    assertTrue(presenter.contains("NO_RUNTIME"));
    assertTrue(presenter.contains("NO_QUOTES"));
    assertTrue(presenter.contains("NOT_PAY_DAY"));
    assertTrue(presenter.contains("NO_PAYABLE_ITEMS"));
    assertFalse(presenter.contains("runtimeStateHash"));
    assertFalse(presenter.contains("actionHash"));
    assertFalse(presenter.contains("claimHash"));
  }

  @Test
  void englishAndChineseDividendKeysArePresent() throws IOException {
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");
    for (String key :
        new String[] {
          "sxb.ui.dividend.title",
          "sxb.ui.dividend.empty.no_runtime",
          "sxb.ui.dividend.empty.no_quotes",
          "sxb.ui.dividend.empty.not_pay_day",
          "sxb.ui.dividend.direction.receivable",
          "sxb.ui.dividend.direction.payable",
          "sxb.ui.dividend.payment.partial",
          "sxb.ui.dividend.action.pay"
        }) {
      assertTrue(english.contains("\"" + key + "\""));
      assertTrue(chinese.contains("\"" + key + "\""));
    }
  }

  @Test
  void mainTerminalPanelWiresDividendReadAndClaimOnlyPaymentSeparately() throws IOException {
    String dialog = read(UI + "TradingTerminalDialogPlugin.java");
    String launcher = read(UI + "TradingTerminalLauncher.java");
    assertTrue(dialog.contains("DividendUiProvider"));
    assertTrue(dialog.contains("DividendPaymentUiCommandPort"));
    assertTrue(dialog.contains("OPTION_DIVIDEND_CONFIRM"));
    assertFalse(dialog.contains("settle(claimId,"));
    assertTrue(launcher.contains("new StarsectorDividendUiProvider(sessionProvider)"));
  }

  @Test
  void productionPersistenceUsesSingleKeySnapshotForCommittedRuntime() throws IOException {
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    assertTrue(plugin.contains("persistence.restoreIfPresent()"));
    assertTrue(plugin.contains("persistence.bootstrap(freshPlan.requestJson())"));
    assertTrue(plugin.contains("persistence.save(authority)"));
    assertFalse(plugin.contains("rustDividendRuntimeText()"));
    assertFalse(plugin.contains("CoreSessionRuntimePersistenceCoordinator"));
  }

  private static String read(String relativePath) throws IOException {
    String source =
        new String(Files.readAllBytes(ROOT.resolve(relativePath)), StandardCharsets.UTF_8);
    if (relativePath.endsWith("TradingTerminalDialogPlugin.java")) {
      String controllerPath =
          relativePath.replace(
              "TradingTerminalDialogPlugin.java", "TradingTerminalSessionController.java");
      source +=
          "\n"
              + new String(
                  Files.readAllBytes(ROOT.resolve(controllerPath)), StandardCharsets.UTF_8);
    }
    return source;
  }
}
