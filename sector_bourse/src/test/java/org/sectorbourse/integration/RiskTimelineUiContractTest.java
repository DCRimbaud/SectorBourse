/*
 * 职责：静态验证风险时间线直接经 Rust ABI77 接线、视口容量和终端单一构造器契约。
 * 边界：只读取 UI 源码，不启动游戏或依赖 adapter source set 的测试类路径。
 */
package org.sectorbourse.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

class RiskTimelineUiContractTest {
  private static final Path PROJECT_ROOT = Paths.get(".").toAbsolutePath().normalize();
  private static final String UI_ROOT =
      "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/";

  @Test
  void pluginProjectsTimelineDirectlyThroughRustBoundaryWithoutLegacyPresenter()
      throws IOException {
    String dialog = read(UI_ROOT + "TradingTerminalDialogPlugin.java");
    String timeline = methodBody(dialog, "private RiskEventTimelineViewV1 riskTimeline(");

    assertTrue(dialog.contains("RISK_TIMELINE_MAX_EVENTS = 20"));
    assertTrue(
        timeline
            .replaceAll("\\s+", "")
            .contains(
                "StarsectorRiskEventTimelineProjectionV1.INSTANCE.project("
                    + "snapshot,RISK_TIMELINE_MAX_EVENTS)"));
    assertFalse(dialog.contains("RiskTimelineUiPresenterV1"));
    assertFalse(Files.exists(PROJECT_ROOT.resolve(UI_ROOT + "RiskTimelineUiPresenterV1.java")));
  }

  @Test
  void accountAndDiagnosticsRenderTimelineButReadOnlyProductPagesDoNot() throws IOException {
    String dialog = read(UI_ROOT + "TradingTerminalDialogPlugin.java");
    String accountPage =
        section(
            dialog,
            "private ReadOnlyDataContentV1 accountPageContent(",
            "private ReadOnlyDataContentV1 accountActivityContent(");
    String accountActivity =
        section(
            dialog,
            "private ReadOnlyDataContentV1 accountActivityContent(",
            "private String ledgerEventText(");
    String accountRiskSection =
        section(
            dialog,
            "private void appendAccountRiskBlocks(",
            "private List<ReadOnlyDataContentV1.ColumnV1> fillColumns()");
    String diagnostics =
        section(
            dialog,
            "private ReadOnlyDataContentV1 diagnosticsMainContent(",
            "private String diagnosticMarketStatusSummary(");
    String refresh =
        section(
            dialog,
            "private void refreshWorkstationDataRegions()",
            "private boolean refreshProductQuotes(");
    String fundSection =
        section(
            dialog,
            "private void renderWorkstationFundDetail(",
            "private void renderWorkstationCommoditySummary(");
    String commoditySection =
        section(
            dialog,
            "private void renderWorkstationCommodityQuote(",
            "private void buildWorkstationPriceChart(");

    assertTrue(accountPage.contains("appendAccountRiskBlocks(blocks, snapshot)"));
    assertTrue(accountPage.contains("accountActivityContent(snapshot, viewportHeight)"));
    assertTrue(accountPage.contains("blocks.addAll(activity.blocks())"));
    assertTrue(
        accountActivity.contains("RiskEventTimelineViewV1 timeline = riskTimeline(snapshot)"));
    assertTrue(accountActivity.contains("TradingListWindowV1.page(timeline.events()"));
    assertFalse(accountRiskSection.contains("appendDiagnosticsRiskTimelineBlocks("));
    assertFalse(accountRiskSection.contains("RiskEventTimelineViewV1"));
    assertTrue(accountRiskSection.contains("riskStatusText(risk.status())"));
    assertTrue(diagnostics.contains("appendDiagnosticsRiskTimelineBlocks(blocks, snapshot)"));
    assertTrue(diagnostics.contains("riskEventLine(event)"));
    assertTrue(diagnostics.contains("timeline.isEmpty()"));
    assertTrue(diagnostics.contains("sxb.ui.risk.timeline.empty"));
    assertTrue(diagnostics.contains("currentRiskStateCode(snapshot)"));
    assertFalse(dialog.contains("private void renderWorkstationRisk("));
    assertFalse(dialog.contains("private void renderRiskEventTimeline("));
    assertFalse(dialog.contains("private void renderCircuitBreakerEvidence("));
    assertTrue(refresh.contains("rebuildWorkstationRegion(WorkstationRegionId.QUOTE);"));
    assertFalse(fundSection.contains("renderRiskEventTimeline("));
    assertFalse(commoditySection.contains("renderRiskEventTimeline("));
  }

  @Test
  void singleCompositionRootConstructorBindsAllReadProviders() throws IOException {
    String dialog = read(UI_ROOT + "TradingTerminalDialogPlugin.java");
    Matcher matcher = Pattern.compile("public TradingTerminalDialogPlugin\\(").matcher(dialog);
    int count = 0;
    while (matcher.find()) {
      count++;
    }

    assertEquals(1, count);
    assertTrue(dialog.contains("TerminalTestToolHost testTools)"));
    assertTrue(dialog.contains("ProductQuoteUiProvider productQuoteProvider"));
    assertTrue(dialog.contains("FundUiProvider fundUiProvider"));
    assertTrue(dialog.contains("DividendUiProvider dividendUiProvider"));
    assertTrue(dialog.contains("IndexLevelUiProvider indexLevelProvider"));
  }

  @Test
  void indexFilterCannotExposeOrConfirmEquityOrders() throws IOException {
    String dialog = read(UI_ROOT + "TradingTerminalDialogPlugin.java");

    assertFalse(dialog.contains("pendingOrder"));
    assertTrue(dialog.contains("if (!allowsEquityOrderActions())"));
    assertTrue(dialog.contains("isIndexWorkspaceActive()"));
    assertTrue(dialog.contains("indexLevelRefreshRequested = true"));
  }

  private static String section(String source, String start, String end) {
    int startIndex = source.indexOf(start);
    int endIndex = source.indexOf(end, Math.max(0, startIndex + start.length()));
    assertTrue(startIndex >= 0, "missing section start: " + start);
    assertTrue(endIndex > startIndex, "missing section end: " + end);
    return source.substring(startIndex, endIndex);
  }

  private static String methodBody(String source, String signaturePrefix) {
    int startIndex = source.indexOf(signaturePrefix);
    assertTrue(startIndex >= 0, "missing method: " + signaturePrefix);
    int braceIndex = source.indexOf('{', startIndex);
    assertTrue(braceIndex >= startIndex, "missing method body: " + signaturePrefix);
    int depth = 0;
    for (int index = braceIndex; index < source.length(); index++) {
      char character = source.charAt(index);
      if (character == '{') {
        depth++;
      } else if (character == '}' && --depth == 0) {
        return source.substring(startIndex, index + 1);
      }
    }
    throw new AssertionError("unterminated method: " + signaturePrefix);
  }

  private static String read(String relativePath) throws IOException {
    return new String(
        Files.readAllBytes(PROJECT_ROOT.resolve(relativePath)), StandardCharsets.UTF_8);
  }
}
