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
    String commoditySection =
        section(
            dialog,
            "private void renderWorkstationCommodityQuote(",
            "private void buildWorkstationPriceChart(");

    assertTrue(accountPage.contains("appendAccountRiskBlocks(blocks, snapshot)"));
    assertTrue(accountPage.contains("accountActivityContent(snapshot, viewportHeight)"));
    assertTrue(accountPage.contains("blocks.addAll(activity.blocks())"));
    assertTrue(
        accountActivity.contains(
            "RiskEventTimelineViewV1 timeline = session.riskTimeline(snapshot)"));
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
    assertFalse(commoditySection.contains("renderRiskEventTimeline("));
  }

  @Test
  void singleCompositionRootConstructorBindsOnlyCurrentReadProviders() throws IOException {
    String dialog = read(UI_ROOT + "TradingTerminalDialogPlugin.java");
    Matcher matcher = Pattern.compile("public TradingTerminalDialogPlugin\\(").matcher(dialog);
    int count = 0;
    while (matcher.find()) {
      count++;
    }

    assertEquals(1, count);
    assertTrue(dialog.contains("TerminalTestToolHost testTools)"));
    assertTrue(dialog.contains("ProductQuoteUiProvider productQuoteProvider"));
    assertTrue(dialog.contains("DividendUiProvider dividendUiProvider"));
    assertFalse(dialog.contains("FundUiProvider"));
    assertFalse(dialog.contains("IndexLevelUiProvider"));
  }

  @Test
  void deferredFundAndIndexUiRemainsRemovedFromProduction() throws IOException {
    String dialog = read(UI_ROOT + "TradingTerminalDialogPlugin.java");
    String launcher = read(UI_ROOT + "TradingTerminalLauncher.java");
    String commands = read(UI_ROOT + "TradingCommandProvider.java");
    String[] terminalFragments = {
      "FundUiProvider",
      "IndexLevelUiProvider",
      "StarsectorFund",
      "StarsectorIndexLevel",
      "FundCommandResultUiV1",
      "AssetFilter.FUNDS",
      "AssetFilter.INDEX",
      "OPTION_SELECT_FUND_PREFIX",
      "OPTION_FUND_",
      "isFundWorkspaceActive",
      "isIndexWorkspaceActive",
      "renderFund",
      "buildFund",
      "sxb.ui.fund.",
      "sxb.ui.index."
    };
    for (String fragment : terminalFragments) {
      assertFalse(
          dialog.contains(fragment), "terminal still contains deferred UI fragment: " + fragment);
    }
    String[] wiringFragments = {
      "FundUiProvider",
      "IndexLevelUiProvider",
      "StarsectorFund",
      "StarsectorIndexLevel",
      "FundCommandResultUiV1",
      "submitFundSubscription",
      "submitFundRedemption",
      "cancelFundOrder",
      "prepareFundSettlement"
    };
    for (String fragment : wiringFragments) {
      assertFalse(launcher.contains(fragment), "launcher still wires deferred UI: " + fragment);
      assertFalse(
          commands.contains(fragment), "command port still exposes deferred UI: " + fragment);
    }
    String[] removedTypes = {
      "FundUiProvider.java",
      "StarsectorFundUiProvider.java",
      "StarsectorFundCommandAdapter.java",
      "FundCommandResultUiV1.java",
      "IndexLevelUiProvider.java",
      "StarsectorIndexLevelUiProvider.java"
    };
    for (String removedType : removedTypes) {
      assertFalse(Files.exists(PROJECT_ROOT.resolve(UI_ROOT + removedType)), removedType);
    }
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");
    assertFalse(english.contains("\"sxb.ui.fund."));
    assertFalse(english.contains("\"sxb.ui.index."));
    assertFalse(chinese.contains("\"sxb.ui.fund."));
    assertFalse(chinese.contains("\"sxb.ui.index."));

    assertFalse(dialog.contains("pendingOrder"));
    assertTrue(dialog.contains("if (!allowsEquityOrderActions())"));
    assertTrue(dialog.contains("return assetFilter != AssetFilter.FUTURES;"));
  }

  private static String section(String source, String start, String end) {
    int startIndex = source.indexOf(start);
    if (startIndex < 0) {
      startIndex = source.indexOf(withoutPrivate(start));
    }
    int endIndex = source.indexOf(end, Math.max(0, startIndex + start.length()));
    if (endIndex < 0) {
      endIndex = source.indexOf(withoutPrivate(end), Math.max(0, startIndex + 1));
    }
    assertTrue(startIndex >= 0, "missing section start: " + start);
    assertTrue(endIndex > startIndex, "missing section end: " + end);
    return source.substring(startIndex, endIndex);
  }

  private static String withoutPrivate(String marker) {
    String value = marker.startsWith("private ") ? marker.substring("private ".length()) : marker;
    return value.startsWith("static ") ? value.substring("static ".length()) : value;
  }

  private static String methodBody(String source, String signaturePrefix) {
    int startIndex = source.indexOf(signaturePrefix);
    if (startIndex < 0 && signaturePrefix.startsWith("private ")) {
      String candidate = signaturePrefix.substring("private ".length());
      startIndex = source.indexOf(candidate);
      if (startIndex < 0 && candidate.startsWith("static ")) {
        candidate = candidate.substring("static ".length());
        startIndex = source.indexOf(candidate);
      }
    }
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
