/*
 * 测试职责：验证只读经济预览的市场头部只报告真实市场总数，不读取 Luna 市场行数上限。
 * 失败诊断：若断言失败，检查 TradingTerminalWorkstationLayoutV1 的市场预览头部与输出循环范围。
 */
package org.sectorbourse.adapters.starsector.ui;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import org.junit.jupiter.api.Test;

class TradingTerminalWorkstationLayoutV1Test {
  @Test
  void marketPreviewHeaderUsesActualMarketCountWithoutVisibleMarketLimit() throws Exception {
    String layout =
        new String(
            Files.readAllBytes(
                Paths.get(
                    "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                        + "TradingTerminalWorkstationLayoutV1.java")),
            StandardCharsets.UTF_8);
    int previewHeader = layout.indexOf("sxb.ui.company.economy_overview");
    int marketLoop =
        layout.indexOf("for (GameMarketObservation market : value.markets())", previewHeader);

    assertTrue(previewHeader >= 0);
    assertTrue(marketLoop > previewHeader);
    String headerSource = layout.substring(previewHeader, marketLoop);
    assertFalse(layout.contains("visibleMarketLimit()"));
    assertFalse(headerSource.contains("Math.min"));
    assertTrue(headerSource.contains("+ value.markets().size()"));
  }

  @Test
  void suspendedCompanySelectionAndUnlistedActiveStatusRemainVisible() throws Exception {
    String presenter = readUi("TradingTerminalSessionPresenterV1.java");
    String workstation = readUi("TradingTerminalWorkstationPresenterV1.java");

    int selectionStart = presenter.indexOf("void ensureMarketSelection(");
    int selectionEnd = presenter.indexOf("\n  }", selectionStart);
    assertTrue(selectionStart >= 0 && selectionEnd > selectionStart);
    String selection = presenter.substring(selectionStart, selectionEnd);
    assertTrue(selection.contains("snapshot.markets().containsKey(selectedInstrumentId)"));
    assertFalse(selection.contains("economicCoverage.contains(selectedInstrumentId)"));

    assertTrue(
        presenter.contains(
            "state.instrumentLifecycle() == InstrumentLifecycle.ACTIVE && !state.listed()"));
    int toneStart = workstation.indexOf("CompanyRailContentV1.ToneV1 companySelectionStatusTone(");
    int toneEnd = workstation.indexOf("\n  }", toneStart);
    assertTrue(toneStart >= 0 && toneEnd > toneStart);
    String tone = workstation.substring(toneStart, toneEnd);
    assertTrue(tone.contains("state.listed()"));
    assertTrue(tone.contains("CompanyRailContentV1.ToneV1.MUTED"));
  }

  private static String readUi(String fileName) throws Exception {
    return new String(
        Files.readAllBytes(
            Paths.get(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/" + fileName)),
        StandardCharsets.UTF_8);
  }
}
