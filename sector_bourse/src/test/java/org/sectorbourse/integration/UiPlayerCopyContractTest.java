/*
 * 测试职责：静态锁定普通页面、反馈条、保存提示和 Java2D 示意的玩家文案边界。
 * 边界：只读取源码与双语本地化资源，不启动游戏、不访问真实字体、运行时或正式存档。
 * 失败诊断：指出泄漏内部枚举、诊断码、来源键、技术字段的具体方法、预览文件或资源键。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.integration;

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

class UiPlayerCopyContractTest {
  private static final Path PROJECT_ROOT = Paths.get(".").toAbsolutePath().normalize();
  private static final String UI_ROOT =
      "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/";
  private static final String PREVIEW_ROOT = "tools/ui_preview/org/sectorbourse/preview/";

  @Test
  void ordinaryRuntimeFeedbackUsesPlayerCopyInsteadOfInternalIdentifiers() throws IOException {
    String dialog = read(UI_ROOT + "TradingTerminalDialogPlugin.java");

    String catalog =
        methodBody(dialog, "private CompanyResearchContentV1 catalogCompanyDashboardContent(");
    assertFalse(catalog.contains("sourceModId()"));
    assertFalse(catalog.contains("profileId()"));
    String catalogInspector =
        methodBody(dialog, "private CompanyInspectorContentV1 catalogCompanyInspectorContent(");
    assertFalse(catalogInspector.contains("catalogSource()"));
    assertFalse(catalogInspector.contains("sourceModId()"));

    String stale = methodBody(dialog, "private ReadOnlyDataContentV1 staleInspectorContent(");
    assertFalse(stale.contains("lastRuntimeFailureCode"));
    assertFalse(stale.contains("generationId().value()"));
    assertFalse(stale.contains("snapshot().tick()"));
    assertFalse(stale.contains("SXB-"));

    String orderSide = methodBody(dialog, "private TradingFormContentV1 ordersSidePanelContent(");
    assertTrue(orderSide.contains("orderTimeInForceText(order.timeInForce())"));
    assertFalse(orderSide.contains("order.timeInForce().name()"));

    String accountRisk =
        methodBody(
            dialog,
            "private void appendAccountRiskBlocks(",
            "private List<ReadOnlyDataContentV1.ColumnV1> fillColumns()");
    assertTrue(accountRisk.contains("riskUnavailableReasonText("));
    assertFalse(accountRisk.contains("unavailableReason().map(Enum::name)"));

    String termination = methodBody(dialog, "private String terminationResultText(");
    assertTrue(termination.contains("settlementStatusText(result.status())"));
    assertTrue(termination.contains("settlementReasonText(reason)"));
    assertFalse(termination.contains(".status().name()"));
    assertFalse(termination.contains("recoveryEvidence()"));

    String orderResult = methodBody(dialog, "private String resultText(");
    assertTrue(orderResult.contains("orderCommandStatusText(result.status())"));
    assertTrue(orderResult.contains("orderReasonText(reason)"));
    assertFalse(orderResult.contains(".status().name()"));
    assertFalse(orderResult.contains("recoveryEvidence()"));

    String walletResult = methodBody(dialog, "private String walletResultText(");
    assertTrue(walletResult.contains("walletOutcomeText(result.outcome())"));
    assertFalse(walletResult.contains(".outcome().name()"));
    assertFalse(walletResult.contains("diagnosticCode()"));
    assertFalse(walletResult.contains("recoveryReasonCode()"));

    String walletBlocked = methodBody(dialog, "private String walletRecoveryBlockedText(");
    assertFalse(walletBlocked.contains("diagnosticCode()"));
    assertFalse(walletBlocked.contains("SXB-"));

    String activeOrders = methodBody(dialog, "private void renderActiveOrders(");
    assertFalse(activeOrders.contains(".name()"));
    assertFalse(activeOrders.contains(".append(view.order().orderId())"));
    assertTrue(activeOrders.contains("instrumentDisplayName("));

    String recentFills = methodBody(dialog, "private void renderRecentFills(");
    assertFalse(recentFills.contains(".name()"));
    assertFalse(recentFills.contains("fillId()"));
    assertTrue(recentFills.contains("instrumentDisplayName("));

    String persistence = methodBody(dialog, "private void renderPersistenceStatus(");
    assertTrue(persistence.contains("persistenceSaveEventText(status.saveEvent())"));
    assertFalse(persistence.contains("statusCode()"));
    assertFalse(persistence.contains("generationId()"));
    assertFalse(persistence.contains("diagnosticCode()"));
    assertFalse(persistence.contains("saveEvent().name()"));

    String timeline = methodBody(dialog, "private void appendDiagnosticsRiskTimelineBlocks(");
    assertTrue(timeline.contains("riskEventLine(event)"));
    assertFalse(dialog.contains("RiskTimelineUiPresenterV1"));

    String eventLine = methodBody(dialog, "private String riskEventLine(");
    assertTrue(eventLine.contains("PlayerFacingCopyV1.riskEventSummary(event"));
    assertFalse(eventLine.contains("event.code()"));

    String supply = methodBody(dialog, "private String companyIndustrySupplyText(");
    assertTrue(supply.contains("sxb.ui.company.industry"));
    assertTrue(supply.contains("sxb.ui.company.supply_commodities"));
    assertFalse(supply.contains(".id()"));
    assertFalse(supply.contains(".tick()"));
  }

  @Test
  void previewOrdinaryPagesUseOnlyReadablePlayerLanguage() throws IOException {
    String readOnly = read(PREVIEW_ROOT + "PreviewReadOnlyDataV1.java");
    String staleFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "StaleInspectorFixtureContentV1.java");
    assertTrue(readOnly.contains("StaleInspectorFixtureContentV1.create("));
    assertNoTokens(
        readOnly + staleFixture,
        "\"BUY\"",
        "\"SELL\"",
        "\"LIMIT\"",
        "\"MARKET\"",
        "\"STOP\"",
        "\"MKT\"",
        "\"ACTIVE\"",
        "\"PENDING\"",
        "\"COMPLETED\"",
        "\"CANCELLED\"",
        "\"EXPIRED\"",
        "\"REJECTED\"",
        "\"SXB-UI-RUNTIME-READ\"",
        "\"GEN 7421\"",
        "\"RECALLED 0\"",
        "\"BUY-IN 0\"",
        "\"MARGIN 184.2%\"",
        "\"GROSS 21.8K\"",
        "\"LOAN 0.00\"");

    String controls = read(PREVIEW_ROOT + "PreviewTradingControlsV1.java");
    String tradingForm =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingFormFixtureContentV1.java");
    assertNoTokens(
        controls,
        "\"止盈 + 止损 OCO",
        "\"OCO 需要",
        "\"IM 4,559.00",
        "\"MAX 100",
        "\"LIQ 65.10",
        "\"MARGIN 2.0x\"",
        "\"做多  LONG\"",
        "\"做空  SHORT\"",
        "\"RECALLED 0\"",
        "\"BUY-IN 0\"");
    assertFalse(controls.contains("整笔目标交给系统逐日执行"));
    assertTrue(controls.contains("TradingFormFixtureContentV1.ticket("));
    assertNoTokens(
        tradingForm,
        "\"止盈 + 止损 OCO",
        "\"OCO 需要",
        "\"IM 4,559.00",
        "\"MAX 100",
        "\"LIQ 65.10",
        "\"MARGIN 2.0x\"",
        "\"做多  LONG\"",
        "\"做空  SHORT\"",
        "\"RECALLED 0\"",
        "\"BUY-IN 0\"");

    String workstation = read(PREVIEW_ROOT + "TradingWorkstationPreview.java");
    assertNoTokens(
        workstation,
        "\"GENERATION 00000041",
        "\"Generation 00000041",
        "\"Rust ABI 38",
        "\"Rust ABI 39",
        "\"Persistence ACTIVE",
        "\"CATALOG PUBLIC\"",
        "\"风险 NORMAL",
        "\"BUY-IN 0\"",
        "\"RECALLED 0\"",
        "\"LIQ\"",
        "\"COST\"",
        "\"逐 tick\"");
    assertFalse(workstation.contains("数据已提交"));
    assertFalse(workstation.contains("按当前市值模型估算"));
    assertFalse(workstation.contains("尚未建模"));
  }

  @Test
  void stockMarketRailUsesReadableLocalizedCopy() throws IOException {
    String dialog = read(UI_ROOT + "TradingTerminalDialogPlugin.java");
    String content = methodBody(dialog, "private MarketRailContentV1 buildMarketRailContent(");
    String previewRail = read(PREVIEW_ROOT + "PreviewMarketRailV1.java");
    String marketRailFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "MarketRailFixtureContentV1.java");
    String railView =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "MarketRailViewV1.java");

    assertTrue(content.contains("sxb.ui.workstation.market_watch"));
    assertTrue(content.contains("sxb.ui.workstation.name"));
    assertTrue(content.contains("sxb.ui.workstation.last"));
    assertTrue(content.contains("instrumentDisplayName("));
    assertTrue(content.contains("priceText(market.snapshot().cleanMark())"));
    assertTrue(content.contains("marketRailMetaText("));
    assertFalse(content.contains(".tick()"));
    assertFalse(content.contains("snapshot().tick()"));
    assertTrue(previewRail.contains("MarketRailFixtureContentV1.create("));
    assertTrue(marketRailFixture.contains("\"自选行情\""));
    assertTrue(marketRailFixture.contains("\"自选列表为空。\""));
    assertTrue(railView.contains("row.name()"));
    assertTrue(railView.contains("row.priceText()"));
    assertTrue(railView.contains("row.metaText()"));
    assertFalse(railView.contains("sparkline"));
    assertNoTokens(previewRail, "\"GENERATION", "\"TICK", "SXB-", "\"ACTIVE\"", "\"PENDING\"");
  }

  @Test
  void companyRailUsesReadablePlayerCopyInsteadOfInternalSelectionKeys() throws IOException {
    String dialog = read(UI_ROOT + "TradingTerminalDialogPlugin.java");
    String content = methodBody(dialog, "private CompanyRailContentV1 buildCompanyRailContent(");
    String previewRail = read(PREVIEW_ROOT + "PreviewCompanyRailV1.java");
    String companyRailFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyRailFixtureContentV1.java");

    assertTrue(content.contains("companySelectionDisplayName("));
    assertTrue(content.contains("companySelectionStatusText("));
    assertTrue(content.contains("companySelectionStatusTone("));
    assertTrue(dialog.contains("instrumentDisplayName("));
    assertTrue(dialog.contains("catalogCompanyDisplayName(entry, localization.requestedLocale())"));
    assertTrue(dialog.contains("entry.displayName(locale)"));
    assertFalse(content.contains("snapshot.tick()"));
    assertTrue(previewRail.contains("CompanyRailFixtureContentV1.create("));
    assertTrue(companyRailFixture.contains("\"公司列表\""));
    assertTrue(companyRailFixture.contains("\"搜索公司、行业或势力\""));
    assertTrue(companyRailFixture.contains("\"当前没有可查看的上市公司。\""));
    assertNoTokens(
        previewRail + companyRailFixture, "\"GENERATION", "\"TICK", "SXB-", "\"ACTIVE\"");
  }

  @Test
  void secondarySidePanelPreviewUsesReadablePlayerCopy() throws IOException {
    String previewPanels = read(PREVIEW_ROOT + "PreviewSecondarySidePanelsV1.java");
    String companyInspectorFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyInspectorFixtureContentV1.java");
    String diagnosticsFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "DiagnosticsFixtureContentV1.java");

    assertTrue(previewPanels.contains("CompanyInspectorFixtureContentV1.create("));
    assertTrue(companyInspectorFixture.contains("\"交易快照\""));
    assertTrue(companyInspectorFixture.contains("\"我的持仓\""));
    assertTrue(companyInspectorFixture.contains("\"公司状态\""));
    assertTrue(previewPanels.contains("DiagnosticsFixtureContentV1.side("));
    assertTrue(diagnosticsFixture.contains("\"诊断操作\""));
    assertTrue(diagnosticsFixture.contains("\"不启动游戏、不修改存档。\""));
    assertNoTokens(
        previewPanels, "OPTION_", "\"GENERATION", "\"TICK", "SXB-", "\"ACTIVE\"", "\"PENDING\"");
  }

  @Test
  void catalogsContainPlayerCopyKeysAndAvoidDeveloperTerms() throws IOException {
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");
    String[] required = {
      "sxb.ui.order.command.accepted",
      "sxb.ui.order.command.recovery",
      "sxb.ui.order.short_preview_rejected",
      "sxb.ui.wallet.outcome.completed",
      "sxb.ui.wallet.outcome.record_incomplete",
      "sxb.ui.wallet.feedback_hint",
      "sxb.ui.settlement.status.recovery",
      "sxb.ui.settlement.reason.data_changed",
      "sxb.ui.persistence.save_event.failed",
      "sxb.ui.risk.unavailable_reason.stale_mark",
      "sxb.ui.risk.timeline.market_updated",
      "sxb.ui.diagnostic.field.last_runtime_error",
      "sxb.ui.dividend.auto.group",
      "sxb.ui.dividend.auto.note",
      "sxb.ui.order.clock_not_aligned"
    };
    for (String key : required) {
      assertTrue(containsKey(english, key), "missing en-US key: " + key);
      assertTrue(containsKey(chinese, key), "missing zh-Hans key: " + key);
    }

    String[] ordinaryKeys = {
      "sxb.ui.runtime.unavailable",
      "sxb.ui.runtime.error",
      "sxb.ui.runtime.generation",
      "sxb.ui.order.runtime_unavailable",
      "sxb.ui.order.clock_not_aligned",
      "sxb.ui.order.reason.invalid",
      "sxb.ui.order.reason.replayed",
      "sxb.ui.order.reason.recovery",
      "sxb.ui.wallet.clock_unavailable",
      "sxb.ui.wallet.recovery_unavailable",
      "sxb.ui.wallet.recovery.blocked",
      "sxb.ui.exit_plan.oco_unavailable",
      "sxb.ui.exit_plan.oco_reason",
      "sxb.ui.chart.axis",
      "sxb.ui.chart.first_mark",
      "sxb.ui.risk.breaker.trigger.abnormal_tick",
      "sxb.ui.commodity.confirmed",
      "sxb.ui.commodity.chart.real_daily"
    };
    String[] forbidden = {
      "SXB-", "ABI", "Rust", "tick", "TICK", "OCO", "OHLC", "FIFO", "运行时", "命令参数", "重放已去重", "恢复证据"
    };
    for (String key : ordinaryKeys) {
      String text = messageText(chinese, key);
      assertFalse(text.isEmpty(), "missing zh-Hans text for " + key);
      for (String token : forbidden) {
        assertFalse(
            text.contains(token),
            "developer term '" + token + "' leaked in zh-Hans " + key + ": " + text);
      }
    }
  }

  @Test
  void ordinaryPagesHideDiagnosticDetailsAndLongModelNotes() throws IOException {
    String layout = read(UI_ROOT + "TradingTerminalWorkstationLayoutV1.java");
    String presenter = read(UI_ROOT + "TradingTerminalWorkstationPresenterV1.java");
    String economy = methodBody(layout, "void renderSnapshot(");

    assertFalse(economy.contains("classification_hash"));
    assertFalse(economy.contains("detected_mods"));
    assertFalse(economy.contains("failed_reads"));
    assertFalse(economy.contains("sourceModIds()"));
    assertFalse(economy.contains("classification()."));
    assertFalse(presenter.contains("sxb.ui.company.operations_note"));
    assertFalse(presenter.contains("sxb.ui.company.financials_note"));
    assertFalse(presenter.contains("sxb.ui.company.signal_balance_note"));
    assertFalse(presenter.contains("sxb.ui.company.news_pressure_note"));
    assertFalse(presenter.contains("sxb.ui.market.selection_hint"));
    assertTrue(presenter.contains("sxb.ui.company.ownership_model_note"));
  }

  private static void assertNoTokens(String source, String... tokens) {
    for (String token : tokens) {
      assertFalse(source.contains(token), "preview still contains internal token: " + token);
    }
  }

  private static boolean containsKey(String source, String key) {
    return Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:").matcher(source).find();
  }

  private static String messageText(String source, String key) {
    Matcher matcher =
        Pattern.compile(
                "\""
                    + Pattern.quote(key)
                    + "\"\\s*:\\s*\\{\\s*\"text\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"",
                Pattern.DOTALL)
            .matcher(source);
    return matcher.find() ? matcher.group(1) : "";
  }

  private static String methodBody(String source, String signature) {
    return methodBody(source, signature, null);
  }

  private static String methodBody(String source, String signature, String endSignature) {
    int start = source.indexOf(signature);
    if (start < 0 && signature.startsWith("private ")) {
      String candidate = signature.substring("private ".length());
      start = source.indexOf(candidate);
      if (start < 0 && candidate.startsWith("static ")) {
        start = source.indexOf(candidate.substring("static ".length()));
      }
    }
    assertTrue(start >= 0, "missing method: " + signature);
    if (endSignature != null) {
      int end = source.indexOf(endSignature, start + signature.length());
      if (end < 0) {
        String candidate =
            endSignature.startsWith("private ")
                ? endSignature.substring("private ".length())
                : endSignature;
        end = source.indexOf(candidate, start + 1);
        if (end < 0 && candidate.startsWith("static ")) {
          end = source.indexOf(candidate.substring("static ".length()), start + 1);
        }
      }
      assertTrue(end > start, "missing section boundary: " + endSignature);
      return source.substring(start, end);
    }
    int open = source.indexOf('{', start);
    int close = matchingDelimiter(source, open, '{', '}');
    assertTrue(open >= 0 && close > open, "missing method body: " + signature);
    return source.substring(open + 1, close);
  }

  private static int matchingDelimiter(String source, int open, char opening, char closing) {
    if (open < 0 || open >= source.length() || source.charAt(open) != opening) {
      return -1;
    }
    int depth = 0;
    boolean string = false;
    boolean character = false;
    boolean escaped = false;
    for (int index = open; index < source.length(); index++) {
      char current = source.charAt(index);
      if (escaped) {
        escaped = false;
        continue;
      }
      if ((string || character) && current == '\\') {
        escaped = true;
        continue;
      }
      if (!character && current == '"') {
        string = !string;
        continue;
      }
      if (!string && current == '\'') {
        character = !character;
        continue;
      }
      if (string || character) {
        continue;
      }
      if (current == opening) {
        depth++;
      } else if (current == closing) {
        depth--;
        if (depth == 0) {
          return index;
        }
      }
    }
    return -1;
  }

  private static String read(String relativePath) throws IOException {
    String source =
        new String(Files.readAllBytes(PROJECT_ROOT.resolve(relativePath)), StandardCharsets.UTF_8);
    return TradingTerminalSourceTestSupportV1.expand(relativePath, source);
  }
}
