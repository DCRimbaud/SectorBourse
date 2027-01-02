/*
 * 职责：锁定 Java2D 预览样本与运行时公司目录、状态词、数值格式和默认状态一致。
 * 输入/输出：读取预览/运行时源码和目录资源，只输出断言结果。
 * 不变量：预览不得使用目录外公司名、伪 Ticker 或运行时不会出现的状态/格式文案。
 * 边界：不证明真实 BMFont/CJK、GL 裁剪、DPI 或游戏内点击手感。
 */
package org.sectorbourse.integration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;

/** 防止离线预览再次脱离游戏内真实数据口径。 */
class PreviewRuntimeParityContractTest {
  private static final String PREVIEW = "tools/ui_preview/org/sectorbourse/preview/";
  private static final String FRAMEWORK =
      "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/";
  private static final String DIALOG =
      "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
          + "TradingTerminalDialogPlugin.java";
  private static final String ZH =
      "src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json";
  private static final String EN =
      "src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json";
  private static final String CATALOG =
      "mod/sector_bourse/data/config/sector_bourse/company_catalog.csv";
  private static final String CATALOG_DIRECTORY =
      "mod/sector_bourse/data/config/sector_bourse/company_catalog.d";
  private static final Pattern QUOTED = Pattern.compile("\"([^\"]*)\"");

  @Test
  void previewCatalogUsesOnlyRealDirectoryIdentities() throws IOException {
    String sample = read(PREVIEW + "PreviewCatalogSampleV1.java");
    List<String> names = stringArray(sample, "PUBLIC_NAMES");
    List<String> tickers = stringArray(sample, "PUBLIC_TICKERS");
    List<String> statuses = stringArray(sample, "PUBLIC_STATUSES");
    List<String> lifecycles = stringArray(sample, "PUBLIC_LIFECYCLES");
    List<String> candidates = stringArray(sample, "CANDIDATE_NAMES");

    assertEquals(names.size(), tickers.size());
    assertEquals(names.size(), statuses.size());
    assertEquals(names.size(), lifecycles.size());
    assertTrue(names.size() >= 20);
    assertTrue(candidates.size() >= 10);

    Map<String, String> tickerByName = new LinkedHashMap<String, String>();
    Map<String, String> stateByName = new LinkedHashMap<String, String>();
    Map<String, String> profileByName = new LinkedHashMap<String, String>();
    for (Path path : catalogFiles()) {
      for (String line : read(path.toString()).split("\\r?\\n")) {
        List<String> columns = quotedValues(line);
        if (columns.size() < 10) {
          continue;
        }
        tickerByName.put(columns.get(5), columns.get(7));
        stateByName.put(columns.get(5), columns.get(9));
        profileByName.put(columns.get(5), columns.get(1));
      }
    }
    assertFalse(tickerByName.isEmpty());

    for (int index = 0; index < names.size(); index++) {
      String name = names.get(index);
      assertEquals(tickerByName.get(name), tickers.get(index), "unregistered ticker for " + name);
      assertTrue(
          profileByName.getOrDefault(name, "").startsWith("company.sector."),
          "preview rail company must use a semantic sector identity: " + name);
    }
    for (String candidate : candidates) {
      assertNotNull(stateByName.get(candidate), "catalog candidate missing: " + candidate);
      assertNotEquals("PUBLIC", stateByName.get(candidate), "listed company in candidate view");
    }
    assertTrue(sample.contains("\"可交易\""));
    assertTrue(sample.contains("\"已暂停\""));
    assertFalse(sample.contains("\"正常\""));

    String joinedPreviews = allPreviewSources();
    assertFalse(joinedPreviews.contains("SXB%02d"));
    assertFalse(joinedPreviews.contains("奇科莫兹托克"));
    assertFalse(joinedPreviews.contains("采矿 / 冶炼"));
    assertFalse(joinedPreviews.contains("科尔文重工"));
  }

  @Test
  void previewAndRuntimeUseMatchingPlayerFacingFormats() throws IOException {
    String zh = read(ZH);
    String context = read(FRAMEWORK + "ContextHeaderFixtureContentV1.java");
    String previewContext = read(PREVIEW + "PreviewContextHeaderV1.java");
    String headerFixture = read(FRAMEWORK + "WorkstationHeaderFixtureContentV1.java");
    String readOnly = read(PREVIEW + "PreviewReadOnlyDataV1.java");
    String diagnostics = read(FRAMEWORK + "DiagnosticsFixtureContentV1.java");
    String chart = read(FRAMEWORK + "PriceChartFixtureContentV1.java");
    String controls = read(PREVIEW + "PreviewTradingControlsV1.java");
    String tradingForm = read(FRAMEWORK + "TradingFormFixtureContentV1.java");
    String screener = read(FRAMEWORK + "MarketScreenerFixtureContentV1.java");
    String companyResearch = read(FRAMEWORK + "CompanyResearchFixtureContentV1.java");
    String workstation = read(PREVIEW + "TradingWorkstationPreview.java");
    String sample = read(PREVIEW + "PreviewCatalogSampleV1.java");

    assertContainsAll(
        "context header",
        context,
        "科尔文材料集团 - 采矿 - 有机物、矿石",
        "持仓均价 1326.00",
        "保证金比例 184.2%",
        "消费品 -2.10%   防务 +1.40%");
    assertTrue(context.contains("候选 / 产业未覆盖"));
    assertTrue(previewContext.contains("ContextHeaderFixtureContentV1.trading("));
    assertTrue(previewContext.contains("ContextHeaderFixtureContentV1.company("));
    assertTrue(sample.contains("\"采矿\""));
    assertTrue(sample.contains("\"精炼\""));
    assertTrue(sample.contains("\"重工业\""));

    assertContainsAll(
        "read-only retained pages",
        readOnly,
        "new ReadOnlyDataViewV1(",
        "StaleInspectorFixtureContentV1.create(",
        "new AccountDashboardViewV1(",
        "AccountFixtureContentV1.dashboard(",
        "AccountFixtureContentV1.calendar(");
    assertContainsAll(
        "diagnostics fixture",
        diagnostics,
        "上市 51   停牌 27   退市 4   结算 0   其他 0",
        "市场点 240   风险   警告   风险预警",
        "权重 1x",
        "sxb.diagnostic.export",
        "sxb.test:scenario-1");
    assertTrue(readOnly.contains("DiagnosticsFixtureContentV1.page(PreviewCopyV1::t)"));
    assertFalse(readOnly.contains("已结算 0"));
    assertFalse(readOnly.contains("风险 警告  保证金"));
    assertFalse(readOnly.contains("科尔文材料 40 股"));

    assertContainsAll(
        "price chart",
        chart,
        "CreditAmountFormatter",
        "\"量 \"",
        "\"开盘 \"",
        "\"最新 \"",
        "LocalDate.of(206, 3, 26)",
        "DEFAULT_PRICE_RAW");
    assertFalse(chart.contains("\"VOL \""));
    assertFalse(chart.contains("\"HIST \""));
    assertFalse(chart.contains("206.%02d.%02d"));

    assertContainsAll(
        "trading controls",
        tradingForm,
        "\"快捷幅度\"",
        "\"100% / 100 股\"",
        "\"撤单前有效\"",
        "1367.70",
        "+4.17K cr",
        "184.20%",
        "1535.00",
        "\"输入整数信用点。\"",
        "\"提交\"");
    assertTrue(controls.contains("TradingFormFixtureContentV1.ticket("));
    assertTrue(controls.contains("TradingFormFixtureContentV1.exitPlan("));
    assertTrue(controls.contains("TradingFormFixtureContentV1.numericInputDeposit("));
    assertFalse(controls.contains("\"preview-ticket-"));
    assertFalse(tradingForm.contains("\"preview-ticket-"));
    assertFalse(tradingForm.contains("\"85% / 85 股\""));
    assertFalse(tradingForm.contains("滑杆 1%"));
    assertFalse(tradingForm.contains("94.32"));

    assertContainsAll(
        "market screener",
        screener,
        "ReadOnlyDataContentV1.metrics(",
        "\"行情快照\"",
        "\"买卖报价\"",
        "\"公司与持仓\"",
        "preview-market-position",
        "preview-market-status",
        "\"页 1/\" + pageCount",
        "\"周期涨跌\"",
        "晶格材料集团 - 采矿 - 有机物、矿石");
    assertFalse(screener.contains("采矿 / 冶炼"));
    assertFalse(screener.contains("51 上涨"));

    assertContainsAll(
        "trading workstation",
        workstation,
        "PreviewTradingControlsV1.drawTicket(",
        "new TradingWorkstationHeaderViewV1(",
        "WorkstationHeaderFixtureContentV1.create(",
        "CompanyResearchFixtureContentV1.content(",
        "PreviewReadOnlyDataV1.drawAccountDashboard(",
        "PreviewReadOnlyDataV1.drawAccountCalendar(");
    assertContainsAll(
        "shared workstation header fixture",
        headerFixture,
        "SectorBreadthTableViewV1.EntryV1(",
        "\"采矿\"",
        "\"+0.70%\"",
        "\"精炼\"",
        "\"+0.20%\"",
        "WorkspaceId.COMPANY_RESEARCH",
        "sxb.workspace:\" + workspace.id()");
    assertContainsAll(
        "company research fixture",
        companyResearch,
        "CompanyResearchContentV1.newsBoard(",
        "\"342.00M\"",
        "t(\"全部历史\")");
    // 公司资讯已经统一为单一纵向滚动板；夹具若继续按分页容量裁剪，预览会再次与生产
    // “一次加载完整历史列表”的 retained 结构分叉。
    assertFalse(companyResearch.contains("CompanyResearchViewV1.newsPageCapacity"));
    assertFalse(workstation.contains("new CompanyResearchContentV1("));
    // 预览顶栏必须复用生产 retained Header；手绘第二实现会让导航与英文布局和实机漂移。
    assertFalse(workstation.contains("PreviewRedesignHeaderV1"));
    assertFalse(workstation.contains("本周广度"));
    assertFalse(workstation.contains("TradingNavigationViewV1.joinStatusItems("));
    assertFalse(workstation.contains("\"商业服务\""));
    assertFalse(workstation.contains("\"行星基础设施\""));

    assertContainsAll(
        "runtime/localization vocabulary",
        zh,
        "\"text\": \"可交易\"",
        "\"text\": \"已暂停\"",
        "\"text\": \"周期涨跌\"",
        "\"text\": \"开仓价\"",
        "\"text\": \"保证金比例\"",
        "\"text\": \"撤单前有效\"",
        "\"text\": \"当日有效\"",
        "\"text\": \"快捷幅度\"",
        "\"text\": \"输入整数信用点。\"",
        "\"text\": \"提交\"");
  }

  @Test
  void previewSamplesStayOnOneDocumentedDefaultState() throws IOException {
    String context = read(FRAMEWORK + "ContextHeaderFixtureContentV1.java");
    String previewContext = read(PREVIEW + "PreviewContextHeaderV1.java");
    String workstation = read(PREVIEW + "TradingWorkstationPreview.java");
    String headerFixture = read(FRAMEWORK + "WorkstationHeaderFixtureContentV1.java");
    String chart = read(FRAMEWORK + "PriceChartFixtureContentV1.java");
    String controls = read(PREVIEW + "PreviewTradingControlsV1.java");
    String tradingForm = read(FRAMEWORK + "TradingFormFixtureContentV1.java");
    String rail = read(PREVIEW + "PreviewMarketRailV1.java");
    String railFixture = read(FRAMEWORK + "MarketRailFixtureContentV1.java");
    String companyRail = read(PREVIEW + "PreviewCompanyRailV1.java");
    String companyRailFixture = read(FRAMEWORK + "CompanyRailFixtureContentV1.java");
    String screener = read(FRAMEWORK + "MarketScreenerFixtureContentV1.java");
    String previewScreener = read(PREVIEW + "PreviewMarketScreenerV1.java");
    String sample = read(PREVIEW + "PreviewCatalogSampleV1.java");

    assertEquals("科尔文材料集团", stringConstant(sample, "DEFAULT_COMPANY"));
    assertEquals("CMG", stringConstant(sample, "DEFAULT_TICKER"));
    assertEquals("1367.70", stringConstant(sample, "DEFAULT_PRICE"));
    assertEquals("参议材料工业", stringArray(sample, "PUBLIC_NAMES").get(0));

    assertTrue(context.contains("科尔文材料集团 - 采矿 - 有机物、矿石"));
    assertTrue(context.contains("\"1367.70\""));
    assertTrue(previewContext.contains("ContextHeaderFixtureContentV1."));
    assertTrue(workstation.contains("WorkstationHeaderFixtureContentV1.create("));
    assertTrue(headerFixture.contains("sxb.workspace:\" + workspace.id()"));
    assertFalse(workstation.contains("new TradingWorkstationHeaderViewV1.Content("));
    assertTrue(chart.contains("DEFAULT_COMPANY"));
    assertTrue(chart.contains("DEFAULT_PRICE_RAW"));
    assertTrue(controls.contains("TradingFormFixtureContentV1.ticket("));
    assertTrue(tradingForm.contains("SAMPLE_COMPANY = \"科尔文材料集团\""));
    assertTrue(tradingForm.contains("SAMPLE_PRICE = \"1367.70\""));
    assertTrue(rail.contains("MarketRailFixtureContentV1.create("));
    assertTrue(companyRail.contains("CompanyRailFixtureContentV1.create("));
    assertTrue(companyRailFixture.contains("DEFAULT_COMPANY = \"科尔文材料集团\""));
    assertFalse(companyRail.contains("CompanyRailContentV1.builder("));
    assertTrue(railFixture.contains("科尔文材料集团"));
    assertTrue(railFixture.contains("晶格材料集团"));

    assertTrue(screener.contains("preview-market-row-0"));
    assertTrue(screener.contains("晶格材料集团 - 采矿 - 有机物、矿石"));
    assertFalse(previewScreener.contains("MarketScreenerContentV1.builder("));
    assertTrue(previewScreener.contains("MarketScreenerFixtureContentV1.create("));
    assertFalse(tradingForm.contains("有效杠杆 2.00x  ·  预计触发价"));
    assertTrue(tradingForm.contains("保证金收益达到 +10%（有效杠杆 2.00x）时触发；预计触发价为 1436.09。"));
  }

  @Test
  void previewSecondaryPagesReuseProductionRetainedViewsWithoutParallelPainting()
      throws IOException {
    String workstation = read(PREVIEW + "TradingWorkstationPreview.java");
    String readOnly = read(PREVIEW + "PreviewReadOnlyDataV1.java");
    String controls = read(PREVIEW + "PreviewTradingControlsV1.java");
    String previewSide = read(PREVIEW + "PreviewSecondarySidePanelsV1.java");
    String scene = read(FRAMEWORK + "TradingWorkstationProductionSceneV1.java");
    String headerFixture = read(FRAMEWORK + "WorkstationHeaderFixtureContentV1.java");
    String staleFixture = read(FRAMEWORK + "StaleInspectorFixtureContentV1.java");
    String companyInspectorFixture = read(FRAMEWORK + "CompanyInspectorFixtureContentV1.java");
    String diagnosticsFixture = read(FRAMEWORK + "DiagnosticsFixtureContentV1.java");
    String tradingFormFixture = read(FRAMEWORK + "TradingFormFixtureContentV1.java");
    String presenter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationPresenterV1.java");
    String english = read(EN);
    String allSources = allPreviewSources();

    // 预览可以替换样例数据，但视觉组件只能走生产 retained 树；任一平行手绘入口复现都会让
    // 发布截图再次与玩家实际看到的布局、字体度量和命中区域漂移。
    assertFalse(
        Pattern.compile("new\\s+[A-Za-z0-9_]+ContentV1\\s*\\(").matcher(allSources).find(),
        "preview sources must consume shared framework fixtures instead of constructing Content");
    assertContainsAll(
        "preview retained page routing",
        workstation,
        "PreviewCompanyRailV1.draw(",
        "drawCompanyResearchView(",
        "PreviewSecondarySidePanelsV1.drawCompany(",
        "PreviewReadOnlyDataV1.drawAccountDashboard(",
        "PreviewReadOnlyDataV1.drawAccountCalendar(",
        "PreviewPortholeDeckV1.draw(",
        "\"porthole\"",
        "shellWorkspace != Workspace.PORTHOLE");
    assertContainsAll(
        "preview read-only page content",
        readOnly,
        "new ReadOnlyDataViewV1(",
        "new AccountDashboardViewV1(",
        "AccountFixtureContentV1.dashboard(",
        "AccountFixtureContentV1.calendar(",
        "PreviewPortholeEnvironmentV1.paintPassThrough(");
    // 账户活动样本只能来自生产框架夹具；旧预览自建账本、成交、风险和日历块已删除，
    // 防止修过实机账户页后离线截图仍留在另一套内容树上。
    assertFalse(readOnly.contains("accountContent("));
    assertFalse(readOnly.contains("accountLedgerTable("));
    assertFalse(readOnly.contains("accountFillsTable("));
    assertFalse(readOnly.contains("accountRiskEventBlocks("));
    assertFalse(readOnly.contains("accountCalendarBlocks("));
    assertTrue(readOnly.contains("StaleInspectorFixtureContentV1.create("));
    assertFalse(readOnly.contains("private static ReadOnlyDataContentV1 staleInspectorContent("));
    assertTrue(scene.contains("\"trading.stale.inspector\""));
    assertTrue(scene.contains("StaleInspectorFixtureContentV1.create("));
    assertContainsAll(
        "shared stale inspector fixture",
        staleFixture,
        "\"数据暂不可用 / 已暂停交易\"",
        "\"实时数据暂不可用，交易已暂停。\"",
        "\"活动订单\"",
        "\"最近成交\"",
        "Collections.<ReadOnlyDataContentV1.ActionV1>emptyList()");
    assertFalse(allSources.contains("PreviewCompanyRedesignV1"));
    assertFalse(allSources.contains("PreviewOrdersRedesignV1"));
    assertFalse(allSources.contains("PreviewAccountRedesignV1"));
    assertFalse(allSources.contains("PreviewPortholeRedesignV1"));
    assertFalse(allSources.contains("PreviewTradingCalendarRedesignV1"));
    assertTrue(scene.contains("MarketRailFixtureContentV1.create("));
    assertTrue(scene.contains("WorkstationHeaderFixtureContentV1.create("));
    assertTrue(headerFixture.contains("WorkspaceId.COMPANY_RESEARCH"));
    assertTrue(headerFixture.contains("sxb.workspace:\" + workspace.id()"));
    assertTrue(scene.contains("ContextHeaderFixtureContentV1.trading("));
    assertTrue(scene.contains("CompanyInspectorFixtureContentV1.create("));
    assertTrue(scene.contains("DiagnosticsFixtureContentV1.page("));
    assertTrue(scene.contains("DiagnosticsFixtureContentV1.side("));
    assertTrue(scene.contains("TradingFormFixtureContentV1.ticket("));
    assertTrue(scene.contains("TradingFormFixtureContentV1.exitPlan("));
    assertTrue(scene.contains("TradingFormFixtureContentV1.numericInputDeposit("));
    assertTrue(previewSide.contains("CompanyInspectorFixtureContentV1.create("));
    assertTrue(previewSide.contains("DiagnosticsFixtureContentV1.side("));
    assertFalse(previewSide.contains("new CompanyInspectorContentV1("));
    assertFalse(previewSide.contains("private static TradingFormContentV1 diagnosticsContent("));
    assertTrue(controls.contains("TradingFormFixtureContentV1.ticket("));
    assertTrue(controls.contains("TradingFormFixtureContentV1.exitPlan("));
    assertTrue(controls.contains("TradingFormFixtureContentV1.numericInputDeposit("));
    assertFalse(controls.contains("new TradingFormContentV1("));
    assertFalse(controls.contains("\"preview-ticket-"));
    assertFalse(controls.contains("\"preview-exit-"));
    assertFalse(scene.contains("private static TradingFormContentV1 ticketFormContent("));
    assertFalse(scene.contains("private static TradingFormContentV1 exitPlanContent("));
    assertFalse(scene.contains("private static NumericInputModalV1.Content numericInputContent("));
    assertContainsAll(
        "shared company inspector fixture",
        companyInspectorFixture,
        "CompanyInspectorContentV1.QuoteV1",
        "CompanyInspectorContentV1.HoldingV1",
        "CompanyInspectorContentV1.StatusV1",
        "sxb.workspace:instrument",
        "company.research.tab");
    assertContainsAll(
        "shared diagnostics fixture",
        diagnosticsFixture,
        "ReadOnlyDataContentV1.BlockV1",
        "TradingFormContentV1.ActionV1",
        "sxb.diagnostic.export",
        "sxb.company.migration.review",
        "sxb.test:scenario-1");
    assertContainsAll(
        "shared trading form fixture",
        tradingFormFixture,
        "\"ticket-quote\"",
        "\"ticket-direction\"",
        "\"ticket-order\"",
        "\"ticket-action\"",
        "sxb.ticket.preview",
        "exit-plan-mode-group",
        "sxb.exit.plan.apply",
        "numeric.input.confirm");
    assertFalse(tradingFormFixture.contains("\"preview-ticket-"));
    assertFalse(tradingFormFixture.contains("\"preview-exit-"));
    assertFalse(tradingFormFixture.contains("\"preview-position-"));

    // 账户侧栏已换成共享双按钮检查器：运行时与预览都使用同一个单金额输入与两个等宽动作。
    String walletRuntime =
        methodBody(presenter, "AccountInspectorContentV1 accountInspectorContent(");
    assertTrue(walletRuntime.contains("\"wallet-amount-input\""), "runtime amount input");
    assertTrue(walletRuntime.contains("OPTION_INLINE_DEPOSIT"), "runtime deposit action");
    assertTrue(walletRuntime.contains("OPTION_INLINE_WITHDRAW"), "runtime withdraw action");
    assertTrue(controls.contains("new AccountInspectorViewV1("), "preview shared inspector");
    String previewAccount =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "AccountFixtureContentV1.java");
    assertTrue(previewAccount.contains("\"wallet-amount-input\""), "preview amount input");
    assertContainsAll(
        "compact English wallet labels",
        english,
        "\"sxb.ui.wallet.custom_deposit\": { \"text\": \"Amount\", \"maxLength\": 32 }",
        "\"sxb.ui.wallet.custom_withdraw\": { \"text\": \"Amount\", \"maxLength\": 32 }");
  }

  @Test
  void runtimePanelsReadCommittedSnapshotAndWireRealCommands() throws IOException {
    String dialog = read(DIALOG);
    assertContainsAll(
        "market rail",
        methodBody(dialog, "private MarketRailContentV1 buildMarketRailContent()"),
        "displaySnapshot()",
        "marketIdsForWatchlist(current)",
        "marketRailTone(current, instrumentId, market)",
        "instrumentDisplayName(",
        "buttonPressed(TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX",
        "toggleWatchlistInstrument(",
        "new RailScrollV1(",
        "this::scrollMarketListRows");
    assertContainsAll(
        "company rail",
        methodBody(dialog, "private CompanyRailContentV1 buildCompanyRailContent(int viewHeight)"),
        "displaySnapshot()",
        "companySelectionKeys(current)",
        "companySelectionDisplayName(",
        "companySelectionStatusText(",
        "companySelectionActivation(",
        "buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_FACTION_CYCLE)");
    assertContainsAll(
        "market screener",
        methodBody(dialog, "private MarketScreenerContentV1 marketScreenerContent("),
        "sortedMarketIdsForActiveFilter(snapshot)",
        "projection.sectorAggregates",
        "marketScreenerRows(snapshot",
        "marketSectorHeatTiles(",
        "buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SORT_CHANGE)",
        "buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SCREENER_SELECT_PREFIX");
    assertContainsAll(
        "stock chart",
        methodBody(dialog, "private void buildStockPriceChart("),
        "displaySnapshot()",
        "projectedChartCandles(current",
        "chartOverlayInputs(current",
        "chartEventInputs(current",
        "chartTradeSummaries(current",
        "installPriceChartView(");
    assertContainsAll(
        "orders page",
        methodBody(dialog, "private ReadOnlyDataContentV1 ordersPageContent("),
        "filteredOrders(snapshot)",
        "ensureSelectedOrder(snapshot, filtered)",
        "orderStatusText(",
        "buttonPressed(TradingTerminalSessionController.OPTION_SELECT_ORDER_PREFIX");
    assertContainsAll(
        "account page",
        methodBody(dialog, "private ReadOnlyDataContentV1 accountPageContent("),
        "accountUnrealizedPnlSummary(snapshot)",
        "accountPositionRows(pnlSummary, presenter)",
        "accountUnrealizedPnlSummaryText(pnlSummary)",
        "appendAccountRiskBlocks(blocks, snapshot)");
    assertContainsAll(
        "account pnl summary",
        methodBody(dialog, "private String accountUnrealizedPnlSummaryText("),
        "sxb.ui.account.unrealized_pl",
        "summary.returnPercentText()");
    assertContainsAll(
        "account activity",
        methodBody(dialog, "ReadOnlyDataContentV1 accountActivityContent("),
        "ACCOUNT_ACTIVITY_TABS",
        "ACCOUNT_ACTIVITY_TABS.routeId(",
        "TradingTerminalSessionController.OPTION_ACCOUNT_ACTIVITY_PREFIX",
        "TradingListWindowV1.pageCount(body.itemCount",
        "accountLedgerBody(snapshot, capacity)",
        "accountRiskBody(snapshot, capacity)",
        "accountFillBody(snapshot, capacity)",
        "accountCalendarBody(snapshot)");
    // 正文拆分后仍必须从同一 committed 快照读取账本、成交和风险，禁止页面各自维护第二份数据。
    assertContainsAll(
        "account ledger body",
        methodBody(dialog, "AccountActivityBodyV1 accountLedgerBody("),
        "snapshot.account().recentLedgerEvents()",
        "TradingListWindowV1.page(");
    assertContainsAll(
        "account fills body",
        methodBody(dialog, "AccountActivityBodyV1 accountFillBody("),
        "snapshot.account().recentFills()",
        "Collections.reverse(fills)");
    assertContainsAll(
        "account risk body",
        methodBody(dialog, "AccountActivityBodyV1 accountRiskBody("),
        "riskTimeline(snapshot)",
        "TradingListWindowV1.page(");
    assertContainsAll(
        "diagnostics",
        methodBody(dialog, "private ReadOnlyDataContentV1 diagnosticsMainContent("),
        "safePersistenceStatus()",
        "diagnosticMarketStatusSummary(snapshot)",
        "appendDiagnosticsRiskTimelineBlocks(blocks, snapshot)",
        "ParticipantAttributionPanelV1");
    assertContainsAll(
        "order controls",
        methodBody(dialog, "private TradingFormContentV1 ordersSidePanelContent("),
        "snapshot.activeOrders()",
        "snapshot.terminalOrders()",
        "selectedOrder(snapshot)",
        "orderReasonText(",
        "buttonPressed(actionId)");
    assertContainsAll(
        "position card",
        methodBody(dialog, "private TradingFormContentV1 positionCardContent("),
        "presenter.activeAutoBatchCount",
        "presenter.selectedPositionHasPosition",
        "positionTableRow(",
        "position-close-ratio-",
        "appendPositionExitPriceBlocks(blocks, presenter, labelWidth)",
        "OPTION_POSITION_EXIT_PLAN",
        "OPTION_TICKET_CANCEL_AUTO_BATCH",
        "buttonPressed(TradingTerminalSessionController.OPTION_POSITION_CLOSE)");
    assertContainsAll(
        "company inspector",
        methodBody(dialog, "private CompanyInspectorContentV1 companyInspectorContent("),
        "selectedCatalogCompanyEntry()",
        "catalogCompanyInspectorContent(catalog.get())",
        "session.selectedMarket(snapshot)",
        "sxb.ui.market.enter_trade",
        "OPTION_WORKSPACE_PREFIX",
        "previewMonthlyDividendForDisplay(");
    assertContainsAll(
        "ticket submission",
        methodBody(dialog, "private void submitCurrentTicket()"),
        "submitTicket(currentTicketType()",
        "submitCustomTicket(currentTicketType()");
    assertContainsAll(
        "order commands",
        methodBody(dialog, "private void submitCommand("),
        "commandProvider.previewMarginLong(command)",
        "commandProvider.preview(command)");
    assertContainsAll(
        "order submission",
        methodBody(dialog, "private void submitAcceptedCommand("),
        "commandProvider.submitMarginLong(command",
        "commandProvider.submitAndExecute(command");
    assertContainsAll(
        "cancel command",
        methodBody(dialog, "private void cancelOrder("),
        "commandProvider.cancel(command)");
    assertContainsAll(
        "wallet deposit",
        methodBody(dialog, "private void depositCredits("),
        "commandProvider.executeWalletTransaction(");
    assertContainsAll(
        "wallet withdraw",
        methodBody(dialog, "private void withdrawCredits("),
        "commandProvider.executeWalletTransaction(");
    assertFalse(dialog.contains("appendDividendSideBlocks("));
    assertFalse(dialog.contains("confirmDividendPayment("));
    assertFalse(dialog.contains("dividendCommandPort"));
    assertContainsAll(
        "company migration",
        methodBody(dialog, "private void confirmCompanyCatalogMigration("),
        "companyCatalogMigrationPort.confirm(preview.confirmationToken())");
    assertContainsAll(
        "diagnostic export",
        methodBody(dialog, "private void exportDiagnostics("),
        "TerminalUiDiagnosticBundle.export(");
    assertContainsAll(
        "campaign pause",
        methodBody(dialog, "private void toggleCampaignPause()"),
        "Global.getSector().setPaused(paused)");
    assertFalse(dialog.contains("() -> {}"));
    assertFalse(dialog.contains("ignored -> {}"));
  }

  @Test
  void portholeHierarchyAndUiRecoveryCopyMatchThePreviewTarget() throws IOException {
    String presenter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationPresenterV1.java");
    String input =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationInputV1.java");
    String previewHeader = read(PREVIEW + "PreviewContextHeaderV1.java");
    String contextFixture = read(FRAMEWORK + "ContextHeaderFixtureContentV1.java");
    String previewMain = read(PREVIEW + "TradingWorkstationPreview.java");
    String previewDeck = read(PREVIEW + "PreviewPortholeDeckV1.java");
    String portholeFixtureContent =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "PortholeDeckFixtureContentV1.java");
    String zh = read(ZH);
    String en = read(EN);

    assertContainsAll(
        "runtime porthole context",
        methodBody(presenter, "ContextHeaderContentV1.BuilderV1 portholeContextHeaderContent("),
        "portholeLocationName()",
        "portholeClockStamp()",
        "portholeLocalMarketName()",
        "sxb.ui.porthole.local_market_open",
        "sxb.ui.porthole.controls.frame_glow",
        "visualSettings.frameGlowPercent()",
        "ContextHeaderContentV1.ToneV1.INFO");
    assertContainsAll(
        "runtime porthole controls",
        methodBody(presenter, "PortholeDeckContentV1 portholeDeckContent("),
        "sxb.ui.porthole.controls.title",
        "withFrameGlowPercent",
        "withCrosshairEnabled",
        "withBearingTicksEnabled",
        "withReinforcedFrame",
        "sxb.ui.porthole.assist.title",
        "sxb.ui.porthole.return");
    assertTrue(previewHeader.contains("ContextHeaderFixtureContentV1.porthole("));
    assertTrue(contextFixture.contains("PortholeVisualSettingsV1.DEFAULT_FRAME_GLOW_PERCENT"));
    assertTrue(contextFixture.contains("深锚站 · 本地市场正常交易"));
    assertTrue(contextFixture.contains("装甲观测 · 边框高光 "));
    assertFalse(contextFixture.contains("动态光影"));
    assertContainsAll(
        "preview porthole deck reuses production retained view",
        previewDeck,
        "new PortholeDeckViewV1(",
        "view.focusTargets()",
        "view.portholeBounds()",
        "PortholeDeckFixtureContentV1.create(");
    assertContainsAll(
        "shared porthole fixture content keeps production controls",
        portholeFixtureContent,
        "PortholeDeckContentV1.SliderV1",
        "PortholeDeckContentV1.ToggleV1",
        "\"frame-glow\"",
        "\"crosshair\"",
        "\"bearing-ticks\"",
        "\"reinforced-frame\"");
    assertFalse(portholeFixtureContent.contains("TintV1"));
    assertFalse(portholeFixtureContent.contains("glass-reflection"));
    assertFalse(portholeFixtureContent.contains("flow-speed"));
    assertTrue(
        previewMain.contains("Boolean.getBoolean(\"sxb.preview.ordersHistory\")"),
        "scenario property must drive the historical-orders preview instead of an ignored extra");

    String recovery = methodBody(input, "void recoverFromUiFailure(");
    assertTrue(recovery.contains("sxb.ui.action.failed"));
    assertFalse(recovery.contains("No order was submitted"));
    assertFalse(input.contains("界面操作失败，未提交任何订单"));
    assertTrue(zh.contains("\"text\": \"界面操作未完成，未提交任何交易操作。请重试。\""));
    assertTrue(
        en.contains(
            "\"text\": \"Action did not complete. Nothing was submitted. Please try again.\""));
    assertTrue(zh.contains("\"sxb.ui.workstation.market_watch\""));
    assertTrue(zh.contains("\"text\": \"自选行情\""));
    assertTrue(en.contains("\"text\": \"Watchlist\""));
  }

  @Test
  void previewDirectJava2DPaintIsLimitedToExplicitHostAdapters() throws IOException {
    Pattern directPaint =
        Pattern.compile(
            "\\b(?:graphics|g)\\s*\\.\\s*"
                + "(?:draw|fill|setColor|setPaint|setStroke|setFont|drawString|drawLine|"
                + "fillRect|fillRoundRect)\\s*\\(");
    Path directory = Paths.get(PREVIEW);
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.java")) {
      for (Path path : stream) {
        Path fileNamePath = path.getFileName();
        String fileName = fileNamePath == null ? "" : fileNamePath.toString();
        if (isPreviewHostAdapter(fileName)) {
          continue;
        }
        assertFalse(
            directPaint.matcher(read(path.toString())).find(),
            fileName
                + " must route painting through production retained views or an explicit host adapter");
      }
    }
    assertFalse(Files.exists(directory.resolve("PreviewRedesignPrimitivesV1.java")));
    assertFalse(Files.exists(directory.resolve("PreviewPortholeGlowV1.java")));

    String chrome = read(PREVIEW + "PreviewWorkstationChromeAdapterV1.java");
    assertFalse(chrome.contains("drawString("));
    assertFalse(chrome.contains("segmented("));
    assertFalse(chrome.contains("progressBar("));
    assertFalse(chrome.contains("scrollbar("));
    assertFalse(chrome.contains("tooltip("));

    String porthole = read(PREVIEW + "PreviewPortholeEnvironmentV1.java");
    assertContainsAll(
        "single porthole host adapter",
        porthole,
        "TradingWorkstationPortholeV1.FRAME_BAND",
        "TradingWorkstationPortholeV1.openingRadius(",
        "settings.reinforcedFrame()",
        "paintObservationAids(",
        "AlphaComposite.Clear");
    assertFalse(porthole.contains("glassTint"));
    assertFalse(porthole.contains("writeGlassReflectionGlints("));

    String migration = read(PREVIEW + "PreviewCompanyCatalogMigrationV1.java");
    assertTrue(migration.contains("CompanyMigrationFixtureContentV1.content("));
    assertFalse(migration.contains("\"preview-company-migration-confirm\""));
    String scene = read(FRAMEWORK + "TradingWorkstationProductionSceneV1.java");
    assertTrue(scene.contains("return CompanyMigrationFixtureContentV1.content(actions::press);"));
  }

  private static boolean isPreviewHostAdapter(String fileName) {
    return "Java2DUiRenderContext.java".equals(fileName)
        || "PreviewCampaignBackdropV1.java".equals(fileName)
        || "PreviewPortholeEnvironmentV1.java".equals(fileName)
        || "PreviewWorkstationChromeAdapterV1.java".equals(fileName);
  }

  private static void assertContainsAll(String label, String source, String... expected) {
    String normalizedSource = source.replaceAll("\\s+", "");
    for (String value : expected) {
      assertTrue(
          normalizedSource.contains(value.replaceAll("\\s+", "")),
          label + " missing preview/runtime token: " + value);
    }
  }

  private static String stringConstant(String source, String name) {
    Matcher matcher =
        Pattern.compile("static final String " + name + " = \"([^\"]*)\";").matcher(source);
    assertTrue(matcher.find(), "missing String constant " + name);
    return matcher.group(1);
  }

  private static List<String> stringArray(String source, String name) {
    Matcher matcher =
        Pattern.compile("static final String\\[\\] " + name + " = \\{(.*?)\\};", Pattern.DOTALL)
            .matcher(source);
    assertTrue(matcher.find(), "missing String array " + name);
    return quotedValues(matcher.group(1));
  }

  private static List<String> quotedValues(String source) {
    List<String> values = new ArrayList<String>();
    Matcher matcher = QUOTED.matcher(source);
    while (matcher.find()) {
      values.add(matcher.group(1));
    }
    return values;
  }

  private static String allPreviewSources() throws IOException {
    StringBuilder result = new StringBuilder();
    Path directory = Paths.get(PREVIEW);
    List<Path> files = new ArrayList<Path>();
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.java")) {
      for (Path path : stream) {
        files.add(path);
      }
    }
    for (Path path : files) {
      result.append(read(path.toString())).append('\n');
    }
    return result.toString();
  }

  private static List<Path> catalogFiles() throws IOException {
    List<Path> files = new ArrayList<Path>();
    files.add(Paths.get(CATALOG));
    Path directory = Paths.get(CATALOG_DIRECTORY);
    if (!Files.isDirectory(directory)) {
      return files;
    }
    try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*.csv")) {
      for (Path path : stream) {
        files.add(path);
      }
    }
    return files;
  }

  private static String read(String path) throws IOException {
    String source = new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    return TradingTerminalSourceTestSupportV1.expand(path, source);
  }

  private static String methodBody(String source, String signature) {
    int signatureIndex = source.indexOf(signature);
    if (signatureIndex < 0 && signature.startsWith("private ")) {
      String candidate = signature.substring("private ".length());
      signatureIndex = source.indexOf(candidate);
      if (signatureIndex < 0 && candidate.startsWith("static ")) {
        candidate = candidate.substring("static ".length());
        signatureIndex = source.indexOf(candidate);
      }
    }
    if (signatureIndex < 0) {
      return "";
    }
    int open = source.indexOf('{', signatureIndex);
    int close = matchingDelimiter(source, open, '{', '}');
    return open >= 0 && close > open ? source.substring(open + 1, close) : "";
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
}
