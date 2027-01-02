/*
 * 职责：静态验证可加载 Mod 入口、Ability/Plugin、adapter 窄边界和本地化目录契约。
 * 边界：测试只读取源码与资源，不启动游戏或访问正式存档；任一入口或键集合漂移都应在此失败。
 * 最近修改：2027-01-01。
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
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/**
 * 首个可加载入口切片的静态契约测试。
 *
 * <p>测试只读取源码、模组元数据和本地化资源，不启动游戏；它固定 Plugin、Ability、对话框窄读边界、 生命周期回调与双语键集合，任何一侧漂移都应在真实存档路径之前失败。
 */
class GameEntryContractTest {
  private static final Path PROJECT_ROOT = Paths.get(".").toAbsolutePath().normalize();
  private static final Pattern OPTION_ACTION_PATTERN = Pattern.compile("OPTION_[A-Z0-9_]+");

  @Test
  void modMetadataUsesTheNewIdentityAndExpectedArtifacts() throws IOException {
    String metadata = read("mod/sector_bourse/mod_info.json");

    assertTrue(metadata.contains("\"id\": \"sector_bourse\""));
    assertTrue(metadata.contains("\"modPlugin\""));
    assertTrue(metadata.contains("SectorBourseModPlugin"));
    assertTrue(metadata.contains("jars/SectorBourse.jar"));
    assertTrue(metadata.contains("jars/SectorBourse-starsector.jar"));
    assertTrue(metadata.contains("\"dependencies\""));
    assertTrue(metadata.contains("\"id\": \"lunalib\""));
    assertTrue(metadata.contains("\"name\": \"LunaLib\""));
    assertFalse(metadata.contains("基金"));
    assertFalse(metadata.contains("fund system"));
    assertFalse(metadata.contains("默认英文"));
    assertFalse(metadata.contains("后续大版本"));
    assertFalse(metadata.contains("later major releases"));
  }

  @Test
  void buildAndModMetadataShareTheReleaseVersion() throws IOException {
    Matcher buildVersion =
        Pattern.compile("(?m)^version\\s*=\\s*'([^']+)'$").matcher(read("build.gradle"));
    Matcher metadataVersion =
        Pattern.compile("\"version\"\\s*:\\s*\"([^\"]+)\"")
            .matcher(read("mod/sector_bourse/mod_info.json"));

    assertTrue(buildVersion.find());
    assertTrue(metadataVersion.find());
    assertEquals(buildVersion.group(1), metadataVersion.group(1));
    assertTrue(buildVersion.group(1).matches("0\\.(?:9\\.\\d+-preview|10\\.\\d+)"));
  }

  @Test
  void abilityUsesTheNewStableIdAndPlugin() throws IOException {
    String abilities = read("mod/sector_bourse/data/campaign/abilities.csv");

    assertTrue(abilities.contains(",sxb_open_market,DURATION,"));
    assertTrue(
        abilities.contains("org.sectorbourse.adapters.starsector.ability.TradingTerminalAbility"));
  }

  @Test
  void coreSourceDoesNotImportTheGameApi() throws IOException {
    try (Stream<Path> paths = Files.walk(PROJECT_ROOT.resolve("src/main/java"))) {
      assertTrue(
          paths
              .filter(path -> path.toString().endsWith(".java"))
              .noneMatch(GameEntryContractTest::containsStarsectorImport));
    }
  }

  @Test
  void legacyCompanyCatalogMigrationTransactionAndUiPathsStayDeleted() throws IOException {
    Path coreRoot = PROJECT_ROOT.resolve("src/main/java");
    assertTrue(
        Files.notExists(
            coreRoot.resolve(
                "org/sectorbourse/bootstrap/runtime/"
                    + "CompanyCatalogIdentityMigrationTransactionV1.java")));
    assertTrue(
        Files.notExists(
            coreRoot.resolve(
                "org/sectorbourse/bootstrap/runtime/CompanyCatalogMigrationUiLogic.java")));
    assertNoLegacyCompanyCatalogMigrationPath(coreRoot);
    assertNoLegacyCompanyCatalogMigrationPath(PROJECT_ROOT.resolve("src/starsectorAdapter/java"));
  }

  @Test
  void legacyNpcEquityPlannerAndIndependentPortsStayDeleted() throws IOException {
    String[] removed =
        new String[] {
          "src/main/java/org/sectorbourse/bootstrap/runtime/NpcEquityBootstrapPlanner.java",
          "src/main/java/org/sectorbourse/bootstrap/runtime/NpcEquityBootstrapPlanV1.java",
          "src/main/java/org/sectorbourse/bootstrap/runtime/NpcEquityBootstrapValuationPortV1.java",
          "src/main/java/org/sectorbourse/bootstrap/runtime/SessionRuntimeDigest.java",
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
              + "StarsectorEquityValuationPortV1.java",
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
              + "StarsectorNpcEquityBootstrapValuationPortV1.java",
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
              + "StarsectorEquityMarketLiquidityPolicyProjectionV1.java",
          "src/test/java/org/sectorbourse/bootstrap/runtime/NpcEquityBootstrapPlannerTest.java"
        };
    for (String relative : removed) {
      assertTrue(Files.notExists(PROJECT_ROOT.resolve(relative)), relative);
    }
    assertTrue(
        Files.exists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                    + "StarsectorNpcEquityBootstrapClientV1.java")));
    String bridge =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "SectorBourseNativeBridge.java");
    String bootstrapClient =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorNpcEquityBootstrapClientV1.java");
    assertTrue(bootstrapClient.contains("LiveOperation.PLAN_NPC_EQUITY_BOOTSTRAP"));
    assertTrue(bootstrapClient.contains("SxbOp126PlanNpcEquityBootstrapRequestV1T"));
    assertFalse(bridge.contains("LIVE_OPERATION_READ_NPC_EQUITY_BOOTSTRAP_VALUATION_POLICY"));
    assertFalse(bridge.contains("LIVE_OPERATION_EVALUATE_NPC_EQUITY_BOOTSTRAP_VALUATION"));
    assertFalse(bridge.contains("LIVE_OPERATION_PROJECT_EQUITY_MARKET_LIQUIDITY"));
    assertFalse(bridge.contains("LIVE_OPERATION_EVALUATE_EQUITY_VALUATION"));
    String[] retiredRustAbi =
        new String[] {
          "rust/crates/sxb-abi/src/live_runtime_equity_valuation.rs",
          "rust/crates/sxb-abi/src/live_runtime_equity_market_liquidity_policy.rs",
          "rust/crates/sxb-abi/src/live_runtime_npc_equity_bootstrap.rs"
        };
    for (String relative : retiredRustAbi) {
      assertTrue(Files.notExists(PROJECT_ROOT.resolve(relative)), relative);
    }
  }

  @Test
  void retiredDecomposedParticipantAdaptersAndBridgeEntriesStayDeleted() throws IOException {
    String[] removed =
        new String[] {
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
              + "StarsectorConflictAdaptationEngineV1.java",
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
              + "StarsectorParticipantMarketDayPlanPortV1.java",
          "src/saveProbeTest/java/org/sectorbourse/adapters/starsector/nativebridge/"
              + "StarsectorConflictAdaptationEngineV1Test.java",
          "src/saveProbeTest/java/org/sectorbourse/adapters/starsector/nativebridge/"
              + "StarsectorParticipantMarketDayPlanPortV1Test.java"
        };
    for (String relative : removed) {
      assertTrue(Files.notExists(PROJECT_ROOT.resolve(relative)), relative);
    }
    String bridge =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "SectorBourseNativeBridge.java");
    String classifier =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorEconomyClassifierAdapter.java");
    assertTrue(bridge.contains("LiveOperation.BOOTSTRAP_PARTICIPANT_MARKET_DAY"));
    assertTrue(classifier.contains("LiveOperation.ASSEMBLE_ECONOMY_OBSERVATION"));
    assertFalse(bridge.contains("LIVE_OPERATION_PROJECT_CONFLICT_ADAPTATION"));
    assertFalse(bridge.contains("LIVE_OPERATION_PREPARE_PARTICIPANT_MARKET_DAY_PLAN"));
    assertFalse(bridge.contains("LIVE_OPERATION_SELECT_PARTICIPANT_MARKET_SIGNALS"));
    assertFalse(bridge.contains("LIVE_OPERATION_RESOLVE_DEFAULT_PARTICIPANT_FLOW_POLICY"));
    assertFalse(bridge.contains("projectConflictAdaptation("));
    assertFalse(bridge.contains("prepareParticipantMarketDayPlan("));
    assertFalse(bridge.contains("selectParticipantMarketSignals("));
    assertFalse(bridge.contains("resolveDefaultParticipantFlowPolicy("));
  }

  @Test
  void retiredParticipantPortsAndOrphanedLiquidityPortStayDeleted() {
    String[] removed =
        new String[] {
          "src/main/java/org/sectorbourse/contracts/market/MarketLiquidityPolicyPortV1.java",
          "src/main/java/org/sectorbourse/contracts/participant/"
              + "ConflictAdaptationEnginePortV1.java",
          "src/main/java/org/sectorbourse/contracts/participant/"
              + "ParticipantMarketDayPlanPortV1.java",
          "src/main/java/org/sectorbourse/contracts/participant/"
              + "ParticipantMarketDayPlanV1.java"
        };
    for (String relative : removed) {
      assertTrue(Files.notExists(PROJECT_ROOT.resolve(relative)), relative);
    }
  }

  @Test
  void adapterSourceContainsTheLoadableEntryAndReadOnlyDialog() throws IOException {
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    String ability =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ability/"
                + "TradingTerminalAbility.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    assertTrue(plugin.contains("extends BaseModPlugin"));
    assertTrue(ability.contains("extends BaseDurationAbility"));
    assertTrue(dialog.contains("implements InteractionDialogPlugin"));
    assertFalse(dialog.contains("MarketAPI"));
  }

  @Test
  void freshGameClockAndAbilityRegistrationRespectStarsectorLifecycle() throws IOException {
    String campaignTime =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "StarsectorCampaignTime.java");
    String walletObserver =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorPlayerWalletObserver.java");
    String marketClock =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                + "StarsectorMarketClockScript.java");
    String productObservation =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "StarsectorProductCatalogObservationAdapterV1.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    String retryScript =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "StarsectorBootstrapRetryScript.java");

    assertTrue(campaignTime.contains("timestamp < 0L"));
    assertTrue(walletObserver.contains("StarsectorCampaignTime.gameDay"));
    assertTrue(marketClock.contains("StarsectorCampaignTime.gameDay(clock)"));
    assertTrue(productObservation.contains("StarsectorCampaignTime.gameDay(sector.getClock())"));
    assertTrue(dialog.contains("StarsectorCampaignTime.gameDay"));
    assertTrue(plugin.contains("sector.getPlayerFleet() == null"));
    assertTrue(
        plugin.contains("Terminal ability registration deferred until the player fleet exists."));
    assertTrue(plugin.contains("playerWalletReady()"));
    assertTrue(plugin.contains("Fresh runtime bootstrap deferred until the player wallet exists."));
    assertTrue(plugin.contains("ensureBootstrapRetryScript()"));
    assertTrue(plugin.contains("StarsectorBootstrapRetryScript"));
    assertTrue(retryScript.contains("MAX_ATTEMPTS = 120"));
    assertTrue(retryScript.contains("POLL_INTERVAL_NANOS"));
    assertTrue(retryScript.contains("nanoClock"));
    assertTrue(retryScript.contains("return false;"));
    assertTrue(plugin.contains("hasWritableRuntimeSession()"));
    assertTrue(plugin.contains("RUNTIME_READY"));
  }

  @Test
  void stockOnlyNativeNumericPathsDoNotForkIntoNestedVisualDialogs() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String quantityDialog =
        methodBody(
            dialog,
            "private void openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType"
                + " ticketType)");
    String priceDialog =
        methodBody(
            dialog,
            "private void openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType ticketType)");
    String route = methodBody(dialog, "private boolean routeLegacyStockDialogToNativeTicket(");

    assertTrue(quantityDialog.contains("routeLegacyStockDialogToNativeTicket(ticketType, false)"));
    assertTrue(priceDialog.contains("routeLegacyStockDialogToNativeTicket(ticketType, true)"));
    assertTrue(
        quantityDialog.indexOf("routeLegacyStockDialogToNativeTicket")
            < quantityDialog.indexOf("showCustomVisualDialog("));
    assertTrue(
        priceDialog.indexOf("routeLegacyStockDialogToNativeTicket")
            < priceDialog.indexOf("showCustomVisualDialog("));
    assertTrue(route.contains("openNumericInput(NumericInputTarget.QUANTITY)"));
    assertTrue(route.contains("openNumericInput(NumericInputTarget.PRICE)"));
    assertTrue(route.contains("workstationInspectorOpen = true"));
    assertFalse(dialog.contains("openCommodityQuantityEditor"));
    assertFalse(dialog.contains("OPTION_COMMODITY_PREVIEW_OPEN"));
    assertFalse(dialog.contains("OPTION_COMMODITY_PREVIEW_CLOSE"));
  }

  @Test
  void catalogCompanyCandidatesRemainReadOnlyAndSeparateFromInstrumentSelection()
      throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String candidateKeys = methodBody(dialog, "private List<String> companySelectionKeys(");
    String candidateProjection =
        methodBody(dialog, "private List<CompanyCatalogEntryV1> companyCatalogCandidates(");
    String header = methodBody(dialog, "private void renderCompanyHeader(");
    String main = methodBody(dialog, "private CompanyResearchContentV1 companyResearchContent(");
    String inspector =
        methodBody(dialog, "private CompanyInspectorContentV1 companyInspectorContent(");

    assertTrue(dialog.contains("OPTION_SELECT_CATALOG_COMPANY_PREFIX"));
    assertTrue(dialog.contains("String selectedCatalogCompanyId;"));
    assertTrue(candidateProjection.contains("sessionMarketProjection(current)"));
    assertTrue(dialog.contains("visibleFactions.add(\"player\")"));
    assertTrue(dialog.contains("catalogCompanyDisplayName("));
    assertTrue(dialog.contains("companyDisplayNames.resolve("));
    assertTrue(candidateKeys.contains("sessionMarketProjection(current).companySelectionKeys"));
    assertTrue(
        header.indexOf("selectedCatalogCompanyEntry()")
            < header.indexOf("selectedMarket(snapshot)"));
    assertTrue(
        main.indexOf("selectedCatalogCompanyEntry()") < main.indexOf("selectedMarket(snapshot)"));
    assertTrue(inspector.contains("catalogCompanyInspectorContent("));
    assertTrue(
        methodBody(dialog, "private CompanyInspectorContentV1 catalogCompanyInspectorContent(")
            .contains("sxb.ui.company.catalog_unavailable"));
    assertTrue(dialog.contains("catalogCompanyDashboardContent("));
    assertTrue(dialog.contains("catalogCompanyStatusText("));
  }

  @Test
  void nativeWorkstationKeepsClockChartAndDirectTicketEditingWired() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String rustSession =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "RustTradingRuntimeSessionV1.java");

    assertFalse(dialog.contains("Global.getSector().setPaused(false)"));
    assertFalse(dialog.contains("resumeCampaignTimeForWorkstation"));
    assertFalse(dialog.contains("restoreCampaignTimeState"));
    assertTrue(dialog.contains("campaignPauseIntent.toggle()"));
    assertTrue(dialog.contains("campaignClockAdvance=true"));
    assertTrue(dialog.contains("OPTION_CHART_CANDLE"));
    assertTrue(dialog.contains("drawCandleChart("));
    assertTrue(dialog.contains("CANDLE_BATCH_DIRECTIONS"));
    assertTrue(dialog.contains("for (int direction : CANDLE_BATCH_DIRECTIONS)"));
    assertTrue(dialog.contains("PriceChartProjectedSeriesV1.projectWithExtremes("));
    assertTrue(dialog.contains("visibleCandles.size() == 1"));
    assertTrue(
        dialog.contains(
            "PriceChartBarGeometryV1.centerX(absoluteX, chartWidth, visibleCandles.size(),"
                + " index)"));
    assertTrue(dialog.contains("OPTION_CHART_RESET"));
    assertTrue(dialog.contains("OPTION_CHART_FOLLOW"));
    assertTrue(dialog.contains("PriceChartViewportV1"));
    assertTrue(dialog.contains("PriceChartPriceViewportV1"));
    assertTrue(dialog.contains("event.isMouseScrollEvent()"));
    assertTrue(dialog.contains("event.isCtrlDown()"));
    assertTrue(dialog.contains("event.isShiftDown()"));
    assertTrue(dialog.contains("Mouse.getDX()"));
    assertTrue(dialog.contains("priceChartUiRoot.dispatchInput(wheel)"));
    assertTrue(dialog.contains("chartPriceRange(series)"));
    assertTrue(dialog.contains("PriceChartBarGeometryV1.spacing(chartWidth, candles.size())"));
    assertTrue(dialog.contains("PriceChartBarGeometryV1.candleBodyWidth(spacing)"));
    assertTrue(dialog.contains("PriceChartBarGeometryV1.centerX("));
    assertTrue(dialog.contains("GL11.glLineWidth(runtimeLineWidth(1f));"));
    assertTrue(dialog.contains("runtimeLineWidth("));
    assertTrue(dialog.contains("handleRoutedPointerDown("));
    assertTrue(dialog.contains("weeklyMarketSummary("));
    assertTrue(dialog.contains("periodReturnSummary("));
    assertFalse(dialog.contains("lastCompletedClose"));
    assertFalse(dialog.contains("previousCompletedClose"));
    assertFalse(dialog.contains("PriceChartPeriodV1.FIVE_DAY,"));
    assertTrue(dialog.contains("PriceChartOverlayProjectionV1.project("));
    assertTrue(dialog.contains("drawChartOverlays("));
    assertTrue(dialog.contains("readPriceHistory("));
    assertTrue(
        dialog.contains(
            "TextPanelAPI text = session.nativeWorkstation ? null : dialog.getTextPanel()"));
    assertTrue(
        dialog.contains(
            "renderRuntimeSession(session.nativeWorkstation ? null : dialog.getTextPanel())"));
    assertTrue(dialog.contains("workstationMarketButtonTexts"));
    assertTrue(dialog.contains("campaignClockLines()"));
    assertTrue(dialog.contains("new TradingWorkstationHeaderViewV1("));
    assertTrue(dialog.contains("getDateString()"));
    assertFalse(dialog.contains("AsciiGlitchPatternV1"));
    assertFalse(dialog.contains("asciiAnimationColor("));
    assertFalse(dialog.contains("SmallAsciiGlyphAtlasV1"));
    assertFalse(dialog.contains("workstationAscii"));
    assertFalse(dialog.contains("text.equals(button.getText())"));
    assertTrue(dialog.contains("workstationMarketUniverse.equals(current.markets().keySet())"));
    assertTrue(dialog.contains("marketRegionRebuildRequested || !updateWorkstationMarketRows()"));
    assertTrue(dialog.contains("currentSnapshot == lastWorkstationDataSnapshot"));
    assertTrue(dialog.contains("lastWorkstationSnapshotPresent"));
    assertTrue(dialog.contains("if (!session.nativeWorkstation)"));
    assertTrue(dialog.contains("transparency configuration failed; keeping custom workstation"));
    assertTrue(dialog.contains("releaseWorkstationReferences()"));
    assertTrue(dialog.contains("showCenteredWorkstationPanel()"));
    assertTrue(dialog.contains("panel.getPosition().inMid()"));
    assertTrue(dialog.contains("dialog.hideVisualPanel()"));
    assertTrue(dialog.contains("dialog.setPromptText(\"\")"));
    assertTrue(
        methodBody(dialog, "void configureWorkstationEscapeOption()")
            .contains("dialog.setPromptText(\"\")"));
    assertTrue(dialog.contains("refreshWorkstationQuoteRegion()"));
    assertTrue(dialog.contains("updateStableQuotePanel("));
    assertTrue(
        dialog.contains(
            "quotePanelState.tooltip, session.displaySnapshot().get(), quote.width())"));
    assertTrue(dialog.contains("label.autoSizeToWidth("));
    assertTrue(dialog.contains("region.addHost(element)"));
    assertFalse(dialog.contains("getExternalScroller()"));
    assertTrue(dialog.contains("listRowsY + rowIndex * 22f"));
    assertTrue(rustSession.contains("readHostRuntimeSnapshot("));
    assertTrue(rustSession.contains("readPriceHistoryPage("));
    assertFalse(rustSession.contains("readCommittedMarketView("));
    assertFalse(rustSession.contains("RustCommittedMarketProjectionV1"));
    assertTrue(rustSession.contains("RuntimeJniStageV1.fromCode(stageCode)"));
    assertTrue(rustSession.contains("RuntimePerformanceTelemetryV1.recordJniStage("));
    assertTrue(dialog.contains("fitWorkstationTextLines("));
    assertTrue(dialog.contains("WorkstationTextBudgetV1.maximumLines(hostHeight, 16f)"));
    assertTrue(
        dialog.contains(
            "fitWorkstationTextLines(label, text, Math.max(1f, width - 2f), maximumLines)"));
    assertTrue(dialog.contains("PriceChartProjectedSeriesV1.projectWithExtremes("));
    assertTrue(dialog.contains("PriceChartRenderSeriesV1.buildVisible("));
    assertTrue(dialog.contains("renderMinimumRaw()"));
    assertTrue(dialog.contains("refreshChartPriceAxisLabels()"));
    assertTrue(dialog.contains("OPTION_TICKET_PRICE_LAST"));
    assertTrue(dialog.contains("fillConditionalPriceToCurrentMark()"));
    assertTrue(dialog.contains("PriceChartOverlayProjectionV1.Kind.RISK_FILL"));
    assertTrue(dialog.contains("hasSelectedPositionLiquidationPrice"));
    assertFalse(dialog.contains("LIQUIDATION_PRICE_ESTIMATOR.estimate("));
    assertTrue(dialog.contains("sectorBreadthTickerPages("));
    assertFalse(dialog.contains("drawFilledDiamond("));
    String slider =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingSliderV1.java");
    assertTrue(slider.contains("UiRoundedGlassPaintV1.fillCircle("));
    assertTrue(slider.contains("UiRoundedGlassPaintV1.outlineCircle("));
    assertFalse(slider.contains("paintDiamond("));
    assertTrue(dialog.contains(".movingAverage5()"));
    assertTrue(dialog.contains("OPTION_CHART_PERIOD_CYCLE"));
    assertTrue(dialog.contains("OPTION_CHART_INDICATOR_CYCLE"));
    assertTrue(dialog.contains("series.macd()"));
    assertTrue(dialog.contains("series.kdj()"));
    assertTrue(dialog.contains("drawTechnicalIndicator("));
    assertTrue(dialog.contains("chartPeriod = PriceChartPeriodV1.DAY"));
    assertFalse(dialog.contains("handleChartNavigationKey("));
    assertTrue(dialog.contains("KEY_LSHIFT"));
    assertTrue(dialog.contains("PriceChartPeriodV1.YEAR"));
    assertTrue(
        dialog.contains("PersistenceStatusSummaryV1 status = session.safePersistenceStatus();"));
    assertTrue(dialog.contains("OPTION_TICKET_QUANTITY_EDIT"));
    assertTrue(dialog.contains("OPTION_TICKET_PRICE_EDIT"));
    assertTrue(dialog.contains("openNativeQuantityEditor()"));
    assertTrue(dialog.contains("openNativePriceEditor()"));
    assertTrue(dialog.contains(".append(ticketMode.name())"));
    assertTrue(dialog.contains(".append(orderQuantityDraft)"));
    assertTrue(dialog.contains("if (localStateChanged || snapshotChanged)"));
    assertTrue(dialog.contains("new RetainedOverlayHostPlugin("));
    assertTrue(dialog.contains("bringComponentToTop(modalHost)"));
    assertTrue(dialog.contains("numericInputModalHost = null"));
    assertTrue(dialog.contains("escapeWasDown = true"));
    assertTrue(dialog.contains("cancelNumericInput()"));
    assertTrue(dialog.contains("PlayerNumericInputDialog"));
  }

  @Test
  void closingWorkstationSuppressesChildRegionsAndDropsHeaderRefs() throws IOException {
    String state =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationStateV1.java");
    String paint =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationPaintV1.java");

    String renderBelow = methodBody(state, "public void renderBelow(float alphaMult)");
    String render = methodBody(state, "public void render(float alphaMult)");
    // 对话框关闭过渡期间引擎仍会调度子区域 CustomPanel；根插件已停画并不够，子区域必须共享关闭门禁。
    assertTrue(renderBelow.contains("workstationClosing"));
    assertTrue(renderBelow.contains("!session().nativeWorkstation"));
    assertTrue(render.contains("workstationClosing"));
    assertTrue(render.contains("!session().nativeWorkstation"));

    String release = methodBody(paint, "void releaseWorkstationReferences()");
    // 过去所有其它 retained 根都清了，只有顶栏 root/view 仍被持有，导致关闭后顶栏单项残影。
    assertTrue(release.contains("workstationHeaderUiRoot = null;"));
    assertTrue(release.contains("workstationHeaderView = null;"));
    assertTrue(release.contains("workstationHeaderLayoutDirty = false;"));
  }

  @Test
  void adapterRuntimeBridgeSeparatesCommittedReadsFromNarrowWrites() throws IOException {
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    String launcher =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalLauncher.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String provider =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingSessionProvider.java");
    String commandBridge =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingCommandProvider.java");
    String economyClassifier =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorEconomyClassifierAdapter.java");

    assertFalse(plugin.contains("Optional<CoreSessionRuntime> runtimeSession()"));
    assertFalse(plugin.contains("runtimeMarketSource"));
    assertFalse(plugin.contains("StarsectorMarketClockCatchUpV1"));
    assertTrue(plugin.contains("activeMarketDayOpenSource"));
    assertTrue(plugin.contains("StarsectorCompanyLifecycleObserver"));
    String companyObserver =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorCompanyLifecycleObserver.java");
    assertFalse(companyObserver.contains("CoreSessionRuntime"));
    assertFalse(companyObserver.contains("observeCompanyLifecycle("));
    assertFalse(companyObserver.contains("prepareObservationJson(CoreSessionRuntime"));
    assertTrue(companyObserver.contains("prepareObservation("));
    assertTrue(companyObserver.contains("long gameDay, CompanyDailyObservationContextV1 context"));
    assertFalse(companyObserver.contains("readDailyObservationContext()"));
    // 延迟 bootstrap 会先注册时钟脚本、后安装 Rust 随机目录；观察器必须惰性读取当前
    // canonical 目录，不能把构造时的静态目录固化进下一次 ABI117 请求。
    assertTrue(companyObserver.contains("Supplier<CompanyCatalogV1> companyCatalogLoader"));
    assertTrue(companyObserver.contains("companyCatalogLoader.get()"));
    assertFalse(
        companyObserver.contains("this.companyCatalog = Objects.requireNonNull(companyCatalog"));
    String tradingAuthority =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "RustTradingAuthorityV1.java");
    assertTrue(tradingAuthority.contains("readDailyObservationContext()"));
    assertFalse(companyObserver.contains("tradingSession().industryDisruptionLedger()"));
    assertTrue(plugin.contains("Optional<TradingRuntimeSessionV1> tradingRuntimeSession()"));
    assertTrue(plugin.contains("RustHostRuntimePersistenceV1"));
    assertTrue(plugin.contains("persistence.restoreIfPresent()"));
    assertTrue(plugin.contains("persistence.bootstrap(freshPlan.request())"));
    assertTrue(plugin.contains("persistence.save(authority)"));
    assertTrue(plugin.contains("RustTradingAuthorityV1.fromLiveRuntimeClient("));
    assertTrue(plugin.contains("advanceMarketClockTo("));
    assertTrue(plugin.contains("restoredClient"));
    assertTrue(plugin.contains("restoredClient.readCampaignStartConfigurationSnapshot("));
    assertFalse(plugin.contains(".readCommittedHostView("));
    assertFalse(plugin.contains("CoreSessionRuntimePersistenceCoordinator"));
    assertFalse(plugin.contains("runtimePersistence"));
    assertFalse(plugin.contains("runtimeSaveBridge"));
    assertFalse(
        Files.exists(
            PROJECT_ROOT.resolve(
                "src/main/java/org/sectorbourse/bootstrap/runtime/"
                    + "MarketSealedMigrationTransactionV1.java")));
    assertFalse(
        Files.exists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/"
                    + "StarsectorPersistentDataStateStore.java")));
    assertFalse(
        Files.exists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/"
                    + "PersistentDataStateStoreDiagnosticsV1.java")));
    String authority =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "RustTradingAuthorityV1.java");
    String liveAdapter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "LiveRuntimeDomainAdapterV1.java");
    assertFalse(authority.contains("marketSource"));
    assertFalse(authority.contains("canSafelyRebootstrap"));
    assertFalse(authority.contains("sxb-restore-align-"));
    assertFalse(authority.contains("RustCommittedMarketProjectionV1"));
    assertTrue(authority.contains("RustTradingRuntimeSessionV1"));
    assertTrue(authority.contains("executeNpcTermination("));
    assertTrue(authority.contains("advanceMarketClockTo("));
    assertTrue(authority.contains("advanceToCampaignDay("));
    assertTrue(authority.contains("tradingSession.marketDayOpenCarry()"));
    assertFalse(authority.contains("tradingSession.readSnapshot(accountId).markets()"));
    assertTrue(authority.contains("fromLiveRuntimeClient("));
    assertTrue(authority.contains("LiveRuntimeDomainAdapterV1"));
    assertFalse(authority.contains("CoreSessionRuntime"));
    assertFalse(authority.contains("RustLiveRuntimeConfigMapperV1"));
    assertFalse(authority.contains("restoreCommittedRequest("));
    assertTrue(authority.contains("cashSession.advanceMarketSession("));
    assertTrue(authority.contains("cashSession.liveRuntimeClient()"));
    assertTrue(authority.contains("WORKER_STALL_TIMEOUT_NANOS"));
    assertTrue(authority.contains("SXB-MARKET-WORKER-TIMEOUT"));
    assertTrue(authority.contains("ownerWaitTimedOut()"));
    assertTrue(liveAdapter.contains("SXB-Market-Hang-Watchdog"));
    assertTrue(liveAdapter.contains("SXB-LIVE-HANDLE-TIMEOUT"));
    assertTrue(liveAdapter.contains("quarantinedAfterWorkerTimeout"));
    assertTrue(authority.contains("public static boolean isTerminalRecoveryFailure"));
    assertTrue(plugin.contains("campaignSession.rustAuthorityRebindTerminal"));
    assertTrue(plugin.contains("adoptRustTradingAuthority(session, authority, true)"));
    assertTrue(plugin.contains("StarsectorSaveMarketDatasetDirectoryV1.hasDatasetScope()"));
    assertTrue(plugin.contains("refreshRustAuthoritySnapshotCache(authority)"));
    assertTrue(plugin.contains("RustWalletShortTransactionExecutorV1"));
    assertTrue(plugin.contains("Optional<WalletShortTransactionResultV1>"));
    assertTrue(plugin.contains("executeWalletTransaction("));
    assertTrue(plugin.contains("walletRecoverySnapshot()"));
    assertTrue(plugin.contains("WalletRecoverySnapshotV1 walletRecoverySnapshot()"));
    assertFalse(plugin.contains("recoverWalletSaga("));
    assertFalse(plugin.contains("InMemoryWalletSagaJournal"));
    assertFalse(plugin.contains("WalletSagaService"));
    assertFalse(plugin.contains("checkpointWalletJournal("));
    // 这些源码级守卫让适配器架构无需启动游戏即可测试：对话框只能使用已提交读取和窄命令入口，
    // 不得重新直接持有运行时修改方法。
    assertTrue(plugin.contains("Optional<OrderPreviewV1> previewOrder("));
    assertTrue(plugin.contains("Optional<OrderResultV1> submitAndExecuteOrder("));
    assertTrue(plugin.contains("Optional<OrderResultV1> cancelOrder("));
    assertTrue(plugin.contains("liveFailure.orderReasonCode().orElse(null)"));
    assertFalse(plugin.contains("\"SXB-LIVE-INSUFFICIENT-MARGIN\".equals(diagnostic)"));
    assertFalse(plugin.contains("runtime.get().preview("));
    assertFalse(plugin.contains("runtime.get().submit("));
    assertFalse(plugin.contains("runtime.get().cancel("));
    assertFalse(plugin.contains("runtimePersistence.runtime().walletLedgerPort("));
    assertTrue(plugin.contains("advanceMarketClockForUi(long timestamp)"));
    assertTrue(plugin.contains("ensureMarketClockAlignedForUi(long timestamp)"));
    assertTrue(launcher.contains("SectorBourseModPlugin.tradingRuntimeSession()"));
    assertTrue(launcher.contains("advanceMarketClock"));
    assertTrue(launcher.contains("alignMarketClockForCommand"));
    assertTrue(launcher.contains("TradingCommandProvider"));
    assertTrue(provider.contains("TradingRuntimeSessionV1"));
    assertFalse(provider.contains("Optional<CoreSessionRuntime> read()"));
    assertTrue(dialog.contains("TradingRuntimeSessionV1"));
    assertFalse(dialog.contains("import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;"));
    assertTrue(provider.contains("advanceMarketClock"));
    assertTrue(provider.contains("alignMarketClockForCommand"));
    assertTrue(dialog.contains("runtimeProvider.alignMarketClockForCommand"));
    assertTrue(dialog.contains("runtimeProvider.read()"));
    assertTrue(dialog.contains("companyRailView.searchField().isFocused()"));
    assertTrue(dialog.contains("companyRailUiRoot.requestFocus(null)"));
    assertTrue(dialog.contains("StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID"));
    assertTrue(dialog.contains("snapshot.account()"));
    assertTrue(dialog.contains("snapshot.positionLots()"));
    assertTrue(dialog.contains("snapshot.activeOrders()"));
    assertTrue(dialog.contains("snapshot.primaryMarket()"));
    assertTrue(dialog.contains("snapshot.markets()"));
    assertFalse(dialog.contains("\"sxb.ui.readonly.label.detected_mods\""));
    assertFalse(dialog.contains("OPTION_WALLET_RECOVERY_PREFIX"));
    assertTrue(dialog.contains("walletRecoverySnapshot()"));
    assertTrue(dialog.contains("normalWalletOperationsAllowed()"));
    assertTrue(dialog.contains("\"sxb.ui.wallet.recovery_unavailable\""));
    assertFalse(dialog.contains("recoverWallet("));
    assertTrue(commandBridge.contains("WalletRecoverySnapshotV1 walletRecoverySnapshot()"));
    assertTrue(commandBridge.contains("executeWalletTransaction("));
    assertFalse(commandBridge.contains("recoverWalletSaga("));
    assertTrue(commandBridge.contains("previewMarginLong("));
    assertTrue(commandBridge.contains("submitMarginLong("));
    assertTrue(economyClassifier.contains("AssembleEconomyObservation"));
    assertFalse(economyClassifier.contains("metricAllocation.allocate("));
    assertTrue(dialog.contains("OPTION_SELECT_MARKET_PREFIX"));
    assertTrue(dialog.contains("selectedMarket("));
    assertTrue(dialog.contains("snapshot.riskResult()"));
    assertTrue(dialog.contains("renderRisk("));
    assertFalse(dialog.contains("marketDayCurrent"));
    assertTrue(dialog.contains("StarsectorCampaignTime"));
    assertTrue(dialog.contains("commandProvider.preview("));
    assertTrue(dialog.contains("commandProvider.previewMarginLong("));
    assertTrue(dialog.contains("commandProvider.submitAndExecute("));
    assertTrue(dialog.contains("commandProvider.submitMarginLong("));
    assertTrue(dialog.contains("commandProvider.cancel("));
    assertFalse(dialog.contains("runtime.accountReads()"));
    assertFalse(dialog.contains("runtime.orderReads()"));
    assertFalse(dialog.contains("runtime.currentMarketState()"));
    assertFalse(dialog.contains("runtime.submit("));
    assertFalse(dialog.contains("runtime.preview("));
  }

  @Test
  void nativeWorkstationUsesCustomPanelsWithTextFallback() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String numericDialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "PlayerNumericInputDialog.java");
    assertTrue(dialog.contains("CustomVisualDialogDelegate"));
    assertTrue(dialog.contains("CustomUIPanelPlugin"));
    assertTrue(dialog.contains("showCustomVisualDialog("));
    assertTrue(dialog.contains("showCenteredWorkstationPanel()"));
    assertTrue(dialog.contains("deactivateWorkstationToTextFallback()"));
    assertTrue(dialog.contains("new ContentPanelPlugin()"));
    assertTrue(dialog.contains("buildWorkstationCenter("));
    assertTrue(dialog.contains("WORKSTATION_ACCENT"));
    assertFalse(dialog.contains("OPTION_CONFIRM_PENDING_ORDER"));
    assertFalse(dialog.contains("confirmPendingOrder"));
    assertTrue(dialog.contains("ticketSubmitText(true)"));
    assertTrue(dialog.contains("ticketSubmitText(false)"));
    assertTrue(dialog.contains("submitAcceptedCommand(command, suffix, financing)"));
    assertTrue(dialog.contains("OPTION_TICKET_PREVIEW"));
    assertTrue(dialog.contains("OPTION_TICKET_MARGIN_TOGGLE"));
    assertTrue(dialog.contains("TicketFinancing"));
    assertTrue(dialog.contains("tradingSettings.marginLongEnabled()"));
    assertTrue(dialog.contains("tradingSettings.shortSellingEnabled()"));
    assertTrue(dialog.contains("TicketMode"));
    assertTrue(dialog.contains("OPTION_TICKET_MODE_MARKET"));
    assertTrue(dialog.contains("OPTION_TICKET_MODE_LIMIT"));
    assertTrue(dialog.contains("OPTION_TICKET_MODE_STOP"));
    assertTrue(dialog.contains("positionHitRouter.register("));
    assertTrue(dialog.contains("holder.setForceProcessInput(false);"));
    assertTrue(dialog.contains("element.setForceProcessInput(true);"));
    assertTrue(dialog.contains("workstationHeaderView.setContent("));
    assertTrue(dialog.contains("registerFocusTarget(workstationHeaderView.closeButton())"));
    assertTrue(dialog.contains("accountPositionRows("));
    assertTrue(dialog.contains("CutStyle.NONE"));
    assertTrue(dialog.contains("drawWorkstationChart("));
    assertTrue(dialog.contains("recentCleanMarks("));
    assertTrue(dialog.contains("dialog.showTextPanel()"));
    assertTrue(numericDialog.contains("setOnDismissed("));
    assertTrue(numericDialog.contains("notifyDismissed()"));
  }

  @Test
  void workstationUsesRegionCoordinatesAndDedicatedExitPlanOverlay() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String numericDialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "PlayerNumericInputDialog.java");
    String hitRouter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "UiPositionHitRouterV1.java");

    assertTrue(dialog.contains("buttons.add(new ButtonChromeV1("));
    assertTrue(dialog.contains("x - this.x"));
    assertTrue(dialog.contains("hostTop - scaled(control.y)"));
    assertTrue(hitRouter.contains("containsEvent(event)"));
    assertTrue(dialog.contains("positionHitRouter.dispatchPointerDown("));
    assertTrue(dialog.contains("positionHitRouter.register("));
    assertFalse(dialog.contains("pointerY >= bottom - position.getY()"));
    assertFalse(dialog.contains("target.contains(localX, localY)"));
    assertFalse(dialog.contains("consumeModalPointerEvent(event)"));
    assertFalse(dialog.contains("clearOverlayHitTargets()"));
    assertFalse(dialog.contains("PositionCloseSliderPlugin"));
    assertFalse(dialog.contains("ExitPlanRatioSliderPlugin"));
    assertFalse(dialog.contains("MarginLeverageSliderPlugin"));
    assertFalse(dialog.contains("ExitPlanPercentSliderPlugin"));
    String slider =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingSliderV1.java");
    assertTrue(slider.contains("event.kind() == UiInputEventV1.Kind.POINTER_DOWN"));
    assertTrue(slider.contains("event.kind() == UiInputEventV1.Kind.POINTER_UP && dragging"));
    assertTrue(slider.contains("listener.changed(value, true)"));
    assertFalse(dialog.contains("new RetainedTradingSliderPlugin("));
    assertFalse(dialog.contains("ExitPlanOverlayPlugin"));
    assertFalse(dialog.contains("MarketPeriodMenuOverlayPlugin"));
    assertFalse(dialog.contains("NumericInputOverlayPlugin"));
    assertTrue(dialog.contains("new TradingOverlayPanelV1("));
    assertTrue(dialog.contains("new RetainedOverlayHostPlugin("));
    assertTrue(dialog.contains("UiLayerKindV1.MODAL"));
    assertTrue(dialog.contains("UiLayerKindV1.POPOVER"));
    assertTrue(dialog.contains("exitPlanFormContent()"));
    assertFalse(dialog.contains("marketPeriodMenuContent()"));
    assertTrue(dialog.contains("OPTION_EXIT_PLAN_MODE_PREFIX"));
    assertTrue(dialog.contains("OPTION_EXIT_PLAN_PRICE_EDIT"));
    assertTrue(dialog.contains("OPTION_EXIT_PLAN_APPLY"));
    assertTrue(dialog.contains("createCustomWithAdvanced("));
    assertTrue(dialog.contains("AdvancedOrderSpecV1.takeProfit("));
    assertTrue(dialog.contains("AdvancedOrderSpecV1.trailingStop("));
    assertFalse(dialog.contains("exit-plan-oco-disabled"));
    assertFalse(dialog.contains("drawModalAsciiBorder("));
    assertFalse(dialog.contains("drawModalElectricBorder("));
    assertFalse(dialog.contains("TradingModalPaletteV1"));
    String overlayPanel =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingOverlayPanelV1.java");
    assertTrue(overlayPanel.contains("UiRoundedGlassPaintV1.fillArmorLayered("));
    assertFalse(overlayPanel.contains("paintGlassAccents("));
    assertFalse(overlayPanel.contains("paintEdgeGlitches("));
    assertFalse(overlayPanel.contains("AsciiGlitchPatternV1"));
    assertFalse(dialog.contains("small_fonts8 atlas load"));
    assertFalse(numericDialog.contains("TradingModalPaletteV1"));
    assertTrue(numericDialog.contains("UiTheme.defaults().colors()"));
    assertFalse(numericDialog.contains("drawAsciiBorder("));
    assertFalse(numericDialog.contains("AsciiGlitchPatternV1"));
    assertFalse(numericDialog.contains("SmallAsciiGlyphAtlasV1"));
    assertFalse(dialog.contains("OPTION_POSITION_LEVERAGE"));
  }

  @Test
  void terminalTestToolsExposeOneReadOnlyAcceptanceEntry() throws IOException {
    String settings = read("mod/sector_bourse/data/config/sector_bourse/settings.json");
    String report =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TerminalAcceptanceReportV1.java");
    String telemetry =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/diagnostics/"
                + "RuntimePerformanceTelemetryV1.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String host =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "StarsectorTerminalTestTools.java");
    String launcher =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalLauncher.java");
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");

    assertTrue(settings.contains("\"testing\""));
    assertTrue(settings.contains("\"enabled\": false"));
    assertFalse(settings.contains("\"grantFleetCredits\""));
    assertFalse(settings.contains("\"seedTradingCredits\""));
    assertFalse(settings.contains("\"marketWatchDays\""));
    assertTrue(host.contains("TerminalTestToolHost"));
    assertTrue(host.contains("ACTION_FULL_ACCEPTANCE = \"full-acceptance\""));
    assertTrue(host.contains("runFullAcceptance()"));
    assertTrue(host.contains("TerminalAcceptanceReportV1"));
    assertTrue(host.contains("addManualChecklist("));
    assertFalse(host.contains("ACTION_AUTO_MARKET_BUY"));
    assertFalse(host.contains("SCENARIO_SAVE_RELOAD"));
    assertFalse(host.contains("WalletSagaCommand.deposit("));
    assertFalse(host.contains("commandProvider.submitAndExecute("));
    assertTrue(report.contains("StarsectorTerminalAcceptanceReportProjectionV1.INSTANCE"));
    assertTrue(report.contains("enum CheckStatusV1"));
    assertTrue(report.contains("MANUAL"));
    assertTrue(report.contains("latest-acceptance.json"));
    assertTrue(report.contains("writeTextFileToCommon("));
    assertTrue(telemetry.contains("latest-runtime-metrics.json"));
    assertTrue(telemetry.contains("\"p95Ms\""));
    assertTrue(telemetry.contains("\"p99Ms\""));
    assertTrue(telemetry.contains("root.put(\"schemaVersion\", 4)"));
    assertTrue(telemetry.contains("root.put(\"jni\", jniJson(snapshot))"));
    assertTrue(telemetry.contains("root.put(\"uiStages\", uiStagesJson(snapshot))"));
    assertTrue(telemetry.contains("root.put(\"persistence\", persistenceJson(snapshot))"));
    assertTrue(telemetry.contains("public static void recordJniStage("));
    assertTrue(telemetry.contains("SAMPLER.recordJniStage("));
    assertTrue(telemetry.contains("public static void recordUiStage("));
    assertTrue(telemetry.contains("SAMPLER.recordUiStage("));
    assertTrue(telemetry.contains("public static void recordPersistenceStage("));
    assertTrue(telemetry.contains("SAMPLER.recordPersistenceStage("));
    assertTrue(telemetry.contains("SAMPLER.resetSessionMetrics()"));
    assertTrue(telemetry.contains("stage.stage().code()"));
    assertTrue(telemetry.contains("requires external OS/GPU counter sampling"));
    assertTrue(dialog.contains("RuntimePerformanceTelemetryV1.beginSession()"));
    assertTrue(dialog.contains("RuntimePerformanceTelemetryV1.recordFrame("));
    assertTrue(dialog.contains("RuntimePerformanceTelemetryV1.recordRenderDuration("));
    assertTrue(dialog.contains("RuntimeUiStageV1.ECONOMY_REFRESH"));
    assertTrue(dialog.contains("RuntimeUiStageV1.REGION_REBUILD"));
    assertTrue(dialog.contains("RuntimePerformanceTelemetryV1.writeReport("));
    assertTrue(host.contains("RuntimePerformanceTelemetryV1.snapshot()"));
    assertTrue(host.contains("\"terminal-frames\""));
    assertTrue(host.contains("\"ui-stages\""));
    assertTrue(host.contains("\"jni-stages\""));
    assertTrue(host.contains("\"persistence-stages\""));
    assertTrue(host.contains("jni-stage-p95-p99-during-open-tick-save-load"));
    assertTrue(host.contains("persistence-save-load-wallet-p95-p99"));
    assertTrue(plugin.contains("RuntimePerformanceTelemetryV1.recordPersistenceStage("));
    assertTrue(plugin.contains("RuntimePerformanceTelemetryV1.recordUiStage("));
    assertTrue(plugin.contains("RuntimeUiStageV1.DAY_ADVANCE"));
    assertTrue(plugin.contains("RuntimePersistenceStageV1.RUNTIME_RESTORE"));
    assertTrue(plugin.contains("RuntimePersistenceStageV1.BOOTSTRAP"));
    assertTrue(plugin.contains("RuntimePersistenceStageV1.SAVE"));
    assertFalse(plugin.contains("RuntimePersistenceStageV1.STATE_LOAD"));
    assertFalse(plugin.contains("RuntimePersistenceStageV1.WALLET_CHECKPOINT"));
    assertTrue(english.contains("\"sxb.ui.test.full_acceptance\""));
    assertTrue(chinese.contains("\"sxb.ui.test.full_acceptance\""));
    assertTrue(dialog.contains("OPTION_TEST_PREFIX"));
    assertTrue(dialog.contains("addTestToolOptions("));
    assertTrue(dialog.contains("navigation.current() != WorkspaceId.DIAGNOSTICS"));
    assertTrue(launcher.contains("StarsectorTerminalTestTools.load("));
    assertTrue(plugin.contains("public static String campaignSessionId()"));
    assertTrue(plugin.contains("replaceCampaignSession();"));
  }

  @Test
  void trainingReplayCovers365DayLabelsAndBalancedMixedRegimes() throws IOException {
    String probe =
        read("tools/training_replay/org/sectorbourse/training/" + "TrainingReplayExportProbe.java");
    String script = read("tools/generate-training-replay.ps1");
    String readme = read("tools/training/README.md");

    assertTrue(probe.contains("\"training-replay-export-v2\""));
    assertTrue(probe.contains("int days = 366;"));
    assertTrue(probe.contains("validateMixedBalance("));
    assertTrue(probe.contains("direction.horizon."));
    assertTrue(probe.contains("regimeRows="));
    assertTrue(probe.contains("StandardCopyOption.ATOMIC_MOVE"));
    assertTrue(script.contains("[int]$Days = 366"));
    assertTrue(script.contains("[string[]]$Seeds = @('1', '2', '3')"));
    assertTrue(script.contains("$seedArgument = ($Seeds -join ',')"));
    assertTrue(script.contains("--seeds $seedArgument"));
    assertTrue(readme.contains("-Days 366"));
    assertTrue(readme.contains("positive/negative/zero/missing"));
  }

  @Test
  void starsectorWalletAdapterUsesOneRustDrivenWholeCreditMutation() throws IOException {
    String wallet =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/wallet/"
                + "StarsectorWalletPort.java");

    assertTrue(wallet.contains("observeExactBalance()"));
    assertTrue(wallet.contains("applyExactOnce("));
    assertTrue(wallet.contains("implements WalletHostPortV1"));
    assertTrue(wallet.contains("ApplyResultV1.unknown("));
    assertTrue(wallet.contains("WALLET_QUANTUM_MINOR_UNITS"));
    assertTrue(wallet.contains("credits.set(targetCredits)"));
    assertTrue(wallet.contains("appliedActions"));
    assertTrue(wallet.contains("requireCampaignThread()"));
    assertFalse(wallet.contains("implements WalletPort"));
    assertFalse(wallet.contains("WalletSaga"));
    assertFalse(wallet.contains("wallet.give("));
    assertFalse(wallet.contains("wallet.take("));
  }

  @Test
  void walletShortTransactionContractsStayInsideRetainedProductionJavaFiles() throws IOException {
    String contracts =
        read("src/main/java/org/sectorbourse/contracts/wallet/" + "WalletRecoveryStatusV1.java");
    String session =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "RustAuthoritativeCashSessionV1.java");
    String[] removedPaths = {
      "src/main/java/org/sectorbourse/contracts/wallet/WalletHostPortV1.java",
      "src/main/java/org/sectorbourse/contracts/wallet/WalletShortTransactionModeV1.java",
      "src/main/java/org/sectorbourse/contracts/wallet/WalletShortTransactionResultV1.java",
      "src/main/java/org/sectorbourse/contracts/wallet/WalletShortTransactionStatusKindV1.java",
      "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
          + "RustWalletShortTransactionClientV1.java",
      "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
          + "RustWalletShortTransactionExecutorV1.java"
    };

    assertTrue(contracts.contains("public interface WalletHostPortV1"));
    assertTrue(contracts.contains("public enum WalletShortTransactionModeV1"));
    assertTrue(contracts.contains("public static final class WalletShortTransactionResultV1"));
    assertTrue(contracts.contains("public enum WalletShortTransactionStatusKindV1"));
    assertTrue(session.contains("public static final class RustWalletShortTransactionExecutorV1"));
    assertTrue(session.contains("private static final class RustWalletShortTransactionClientV1"));
    for (String removedPath : removedPaths) {
      assertFalse(Files.exists(PROJECT_ROOT.resolve(removedPath)), removedPath);
    }
  }

  @Test
  void walletCreditLimitDefaultsTo64BitAndUsesTheEditableModSwitch() throws IOException {
    String settings = read("mod/sector_bourse/data/config/sector_bourse/settings.json");
    String adapterSettings =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/wallet/"
                + "StarsectorWalletCreditLimitSettings.java");
    String wallet =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/wallet/"
                + "StarsectorWalletPort.java");
    String projection =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/wallet/"
                + "StarsectorWalletCreditLimitPolicyProjectionV1.java");
    assertTrue(settings.contains("\"extendCreditLimitTo64Bit\": true"));
    assertTrue(adapterSettings.contains("\"data/config/sector_bourse/settings.json\""));
    assertTrue(adapterSettings.contains("\"extendCreditLimitTo64Bit\""));
    assertTrue(adapterSettings.contains("LunaSettingsBridge.load"));
    assertTrue(
        adapterSettings.contains(
            "StarsectorWalletCreditLimitPolicyProjectionV1.INSTANCE.resolve("));
    assertFalse(adapterSettings.contains("WalletCreditLimitPolicyV1.fromExtendedBoolean"));
    assertTrue(projection.contains("LiveOperation.RESOLVE_WALLET_CREDIT_LIMIT"));
    assertTrue(projection.contains("LiveOperation.EVALUATE_WALLET_CREDIT_LIMIT"));
    assertTrue(projection.contains("SxbOp157NormalizeMergedSettingsJsonResultV1T"));
    assertTrue(projection.contains("normalizer.normalize(mergedSettingsJson)"));
    assertTrue(projection.contains("\"wallet-credit-limit-v1\""));
    assertTrue(wallet.contains("WalletCreditLimitPolicyV1"));
    assertTrue(wallet.contains("creditLimitEvaluator.test"));
    assertTrue(wallet.contains("wallet-non-whole-credit-balance"));
    assertTrue(wallet.contains("wallet-credit-limit-exceeded"));
    assertTrue(wallet.contains("requireWithinCreditLimit(expectedBalanceAfter)"));
    assertFalse(wallet.contains("creditLimitPolicy.allows"));
    assertTrue(projection.contains("requireResultOp127"));
    assertTrue(projection.contains("requireResultOp128"));
  }

  @Test
  void playerSettingsPoliciesUseStatelessRustAbi129() throws IOException {
    String projection =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "StarsectorPlayerSettingsPolicyProjectionV1.java");
    String rust = read("rust/crates/sxb-abi/src/live_runtime_player_settings_policy.rs");
    String rustPolicy = read("rust/crates/sxb-application/src/player_settings_policy.rs");
    String[] adapters = {
      read(
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
              + "StarsectorMarketRuntimeSettings.java"),
      read(
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
              + "StarsectorCompanySettings.java"),
      read(
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
              + "StarsectorOrderSettings.java"),
      read(
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
              + "StarsectorProductIndexSettings.java"),
      read(
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
              + "StarsectorTerminalTradingSettings.java"),
      read(
          "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
              + "StarsectorCommodityContractSettings.java")
    };

    assertTrue(projection.contains("LiveOperation.RESOLVE_PLAYER_SETTINGS_POLICY"));
    assertTrue(projection.contains("SxbOp129ResolvePlayerSettingsPolicyRequestV1T"));
    assertTrue(projection.contains("\"MARKET_RUNTIME\""));
    assertTrue(projection.contains("\"COMPANY\""));
    assertTrue(projection.contains("\"ORDER\""));
    assertTrue(projection.contains("\"PRODUCT_INDEX\""));
    assertTrue(projection.contains("\"TERMINAL_TRADING\""));
    assertTrue(projection.contains("\"COMMODITY_CONTRACT\""));
    assertTrue(projection.contains("SxbOp157NormalizeMergedSettingsJsonResultV1T"));
    assertTrue(projection.contains("normalizer.normalize(mergedSettingsJson)"));
    assertFalse(projection.contains("encodeSettings(root)"));
    assertTrue(projection.contains("fail-closed"));
    assertTrue(rust.contains("resolve_json"));
    assertTrue(rust.contains("SXB-PLAYER-SETTINGS-OPERATION"));
    assertTrue(rustPolicy.contains("resolve_market_runtime_settings"));
    assertTrue(rustPolicy.contains("resolve_company_settings"));
    assertTrue(rustPolicy.contains("resolve_order_settings"));
    assertTrue(rustPolicy.contains("resolve_product_index_settings"));
    assertTrue(rustPolicy.contains("resolve_terminal_trading_settings"));
    assertTrue(rustPolicy.contains("resolve_commodity_contract_settings"));
    for (String adapter : adapters) {
      assertTrue(adapter.contains("StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE"));
      assertFalse(adapter.contains("JSONObject"));
      assertFalse(adapter.contains("BigDecimal"));
    }
  }

  @Test
  void campaignStartConfigurationUsesStatelessRustAbi130() throws IOException {
    String rust = read("rust/crates/sxb-abi/src/live_runtime_campaign_start_configuration.rs");
    String rustApp = read("rust/crates/sxb-application/src/campaign_start_configuration.rs");
    String projection =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "StarsectorCampaignStartConfigurationProjectionV1.java");

    assertTrue(projection.contains("LiveOperation.CAMPAIGN_START_CONFIGURATION"));
    assertTrue(projection.contains("SxbOp130CampaignStartConfigurationRequestV1T"));
    assertTrue(projection.contains("SxbOp157NormalizeMergedSettingsJsonResultV1T"));
    assertTrue(projection.contains("normalizer.normalize(mergedSettingsJson)"));
    assertFalse(projection.contains("parseSettings"));
    assertTrue(rust.contains("fn resolve_typed"));
    assertTrue(rust.contains("\"FREEZE\""));
    assertTrue(rust.contains("\"ENCODE\""));
    assertTrue(rust.contains("\"DECODE\""));
    assertTrue(rust.contains("resolve_valuation_policy_typed"));
    assertTrue(rust.contains("CampaignStartConfigurationV1::from_resolved_settings"));
    assertTrue(rustApp.contains("pub fn from_resolved_settings"));
    assertTrue(rustApp.contains("pub fn encode_binary"));
    assertTrue(projection.contains("snapshotRequest("));
    assertTrue(projection.contains("requireResultOp130"));
    assertFalse(projection.contains("RuntimeSnapshotDigest"));
    assertFalse(projection.contains("computeHash"));
  }

  @Test
  void companyCatalogDisplayNameAndStockScopeUseStatelessRustAbi129() throws IOException {
    String projection =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "StarsectorPlayerSettingsPolicyProjectionV1.java");
    String rust = read("rust/crates/sxb-abi/src/live_runtime_player_settings_policy.rs");
    String rustPolicy = read("rust/crates/sxb-application/src/player_settings_policy.rs");
    String catalogSettings =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "CompanyCatalogSettings.java");
    String displaySettings =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "CompanyDisplayNameSettings.java");
    String scopeSettings =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "StockOnlyProductScopeV1.java");
    String displayOverrides =
        read(
            "src/main/java/org/sectorbourse/contracts/company/"
                + "CompanyDisplayNameOverridesV1.java");

    assertTrue(projection.contains("\"COMPANY_DISPLAY_NAME_OVERRIDES\""));
    assertTrue(projection.contains("\"COMPANY_CATALOG_OVERRIDES\""));
    assertTrue(projection.contains("\"STOCK_ONLY_PRODUCT_SCOPE\""));
    assertTrue(projection.contains("resolveCompanyDisplayNames"));
    assertTrue(projection.contains("resolveCompanyCatalogOverrides"));
    assertTrue(projection.contains("resolveStockOnlyProductScope"));
    assertTrue(rust.contains("resolve_company_display_name_overrides"));
    assertTrue(rust.contains("resolve_company_catalog_name_overrides"));
    assertTrue(rust.contains("resolve_stock_only_product_scope"));
    assertTrue(rustPolicy.contains("resolve_company_display_name_overrides"));
    assertTrue(rustPolicy.contains("resolve_company_catalog_name_overrides"));
    assertTrue(rustPolicy.contains("resolve_stock_only_product_scope"));
    assertTrue(rustPolicy.contains("PLAYER_CATALOG_OVERRIDE_KEYS"));
    assertTrue(catalogSettings.contains("resolveCompanyCatalogOverrides"));
    assertFalse(catalogSettings.contains("playerCompanySettingKeys"));
    assertFalse(catalogSettings.contains("playerCivil"));
    assertTrue(displaySettings.contains("resolveCompanyDisplayNames"));
    assertTrue(displaySettings.contains("ofCanonicalMaps"));
    assertTrue(scopeSettings.contains("resolveStockOnlyProductScope"));
    assertFalse(scopeSettings.contains("optBoolean"));
    assertTrue(displayOverrides.contains("ofCanonicalMaps"));
    assertFalse(displayOverrides.contains("parseEntries"));
    assertFalse(displayOverrides.contains("raw.split"));
  }

  @Test
  void creditAmountAbbreviationDefaultsOnAndUsesTheEditableModSwitch() throws IOException {
    String settings = read("mod/sector_bourse/data/config/sector_bourse/settings.json");
    String displaySettings =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "StarsectorCreditAmountDisplaySettings.java");
    String launcher =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalLauncher.java");
    String localization =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TerminalLocalization.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String attributionPanel =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "ParticipantAttributionPanelV1.java");
    String lunaSettings =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "LunaSettingsRegistrar.java");
    String lunaConfig = read("mod/sector_bourse/data/config/LunaSettingsConfig.json");

    assertTrue(settings.contains("\"abbreviateLargeCreditAmounts\": true"));
    assertTrue(settings.contains("\"directionColorConvention\": \"chinese\""));
    assertTrue(settings.contains("\"playerFactionColorPreset\": \"purple\""));
    assertTrue(settings.contains("\"language\": \"auto\""));
    assertTrue(settings.contains("\"initialWorkspace\": \"instrument\""));
    assertTrue(settings.contains("\"showDiagnosticsWorkspace\": true"));
    assertTrue(settings.contains("\"visibleOrderLimit\": 5"));
    assertTrue(settings.contains("\"visibleFillLimit\": 5"));
    assertTrue(settings.contains("\"visibleMarketLimit\": 8"));
    assertTrue(settings.contains("\"visibleIndustryLimit\": 16"));
    assertTrue(settings.contains("\"industryNamesPerMarketLimit\": 4"));
    assertTrue(settings.contains("\"showEconomyPreview\": true"));
    assertTrue(settings.contains("\"showParticipantAttribution\": true"));
    assertFalse(settings.contains("\"showAsciiGlitchEffects\""));
    assertTrue(settings.contains("\"reduceMotion\": false"));
    assertTrue(displaySettings.contains("\"abbreviateLargeCreditAmounts\""));
    assertTrue(displaySettings.contains("\"visibleOrderLimit\""));
    assertTrue(displaySettings.contains("\"visibleFillLimit\""));
    assertTrue(displaySettings.contains("\"visibleMarketLimit\""));
    assertTrue(displaySettings.contains("\"visibleIndustryLimit\""));
    assertTrue(displaySettings.contains("\"industryNamesPerMarketLimit\""));
    assertTrue(displaySettings.contains("\"showDiagnosticsWorkspace\""));
    assertTrue(displaySettings.contains("\"initialWorkspace\""));
    assertTrue(displaySettings.contains("\"showEconomyPreview\""));
    assertTrue(displaySettings.contains("\"showParticipantAttribution\""));
    assertFalse(displaySettings.contains("\"showAsciiGlitchEffects\""));
    assertTrue(displaySettings.contains("\"reduceMotion\""));
    assertTrue(displaySettings.contains("\"directionColorConvention\""));
    assertTrue(displaySettings.contains("\"playerFactionColorPreset\""));
    assertTrue(displaySettings.contains("LunaSettingsBridge.load"));
    assertTrue(displaySettings.contains("TerminalDisplaySettingsV1"));
    assertTrue(displaySettings.contains("abbreviateLargeCreditAmounts"));
    assertTrue(displaySettings.contains("DEFAULT_VISIBLE_ORDER_LIMIT"));
    assertTrue(displaySettings.contains("DEFAULT_VISIBLE_FILL_LIMIT"));
    assertTrue(displaySettings.contains("DEFAULT_VISIBLE_MARKET_LIMIT"));
    assertTrue(displaySettings.contains("DEFAULT_VISIBLE_INDUSTRY_LIMIT"));
    assertTrue(displaySettings.contains("DEFAULT_INDUSTRY_NAMES_PER_MARKET_LIMIT"));
    assertTrue(displaySettings.contains("UI_LOGGING_ENABLED_KEY"));
    assertTrue(displaySettings.contains("UI_LOGGING_DETAILED_KEY"));
    assertTrue(displaySettings.contains("loadUiLoggingEnabled()"));
    assertTrue(displaySettings.contains("loadUiLoggingDetailed()"));
    assertTrue(displaySettings.contains("loadDirectionColorConvention()"));
    assertTrue(displaySettings.contains("loadPlayerFactionColorPreset()"));
    assertTrue(displaySettings.contains("loadVisibleMarketLimit()"));
    assertTrue(displaySettings.contains("loadVisibleIndustryLimit()"));
    assertTrue(displaySettings.contains("loadVisibleFillLimit()"));
    assertTrue(displaySettings.contains("loadIndustryNamesPerMarketLimit()"));
    assertTrue(displaySettings.contains("loadEconomyPreviewEnabled()"));
    assertTrue(displaySettings.contains("loadParticipantAttributionEnabled()"));
    assertFalse(displaySettings.contains("loadAsciiGlitchEffectsEnabled()"));
    assertTrue(localization.contains("\"language\""));
    assertTrue(localization.contains("AUTO_LANGUAGE"));
    assertTrue(launcher.contains("StarsectorCreditAmountDisplaySettings.load()"));
    assertTrue(launcher.contains("displaySettings.abbreviateLargeCreditAmounts()"));
    assertTrue(dialog.contains("visibleOrderLimit"));
    assertTrue(dialog.contains("displaySettings.visibleFillLimit()"));
    assertTrue(dialog.contains("displaySettings.industryNamesPerMarketLimit()"));
    assertTrue(dialog.contains("displaySettings.showParticipantAttribution()"));
    assertFalse(dialog.contains("displaySettings.showAsciiGlitchEffects()"));
    assertTrue(dialog.contains("WorkspaceId.canonicalForNavigation("));
    assertFalse(dialog.contains("WorkspaceId.OVERVIEW"));
    assertTrue(dialog.contains("appendDiagnosticsBlocks("));
    assertTrue(attributionPanel.contains("sxb.ui.attribution.diagnostics.context"));
    assertTrue(dialog.contains("canNavigateTo("));
    assertTrue(dialog.contains("initialWorkspace"));
    assertTrue(dialog.contains("hasSelectedPreviousCleanMark"));
    assertFalse(dialog.contains("previousCleanMark("));
    assertTrue(lunaSettings.contains("sxb_directionColorConvention"));
    assertTrue(lunaSettings.contains("sxb_playerFactionColorPreset"));
    assertFalse(lunaSettings.contains("sxb_language"));
    assertFalse(lunaSettings.contains("English,简体中文,Auto"));
    assertFalse(lunaSettings.contains("sxb_visibleMarketLimit"));
    assertFalse(lunaSettings.contains("sxb_extendCreditLimitTo64Bit"));
    assertTrue(lunaConfig.contains("\"sector_bourse\""));
  }

  @Test
  void developerDiagnosticsAndMarketDatasetRecordingHaveIndependentSwitches() throws IOException {
    String settings = read("mod/sector_bourse/data/config/sector_bourse/settings.json");
    String lunaSettings =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "LunaSettingsRegistrar.java");
    String recorder =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/telemetry/"
                + "MarketDatasetRecorderV1.java");
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");

    assertTrue(settings.contains("\"developerMode\": false"));
    assertTrue(settings.contains("\"marketDatasetRecordingEnabled\": false"));
    assertTrue(
        Files.exists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/telemetry/"
                    + "MarketDatasetRecorderV1.java")));
    assertTrue(recorder.contains("LiveOperation.RECORD_MARKET_DATASET"));
    assertTrue(recorder.contains("queueAfterRustMarketAdvance("));
    assertTrue(recorder.contains("flushOnGameSave("));
    assertTrue(recorder.contains("discardPendingOnGameSave("));
    assertTrue(recorder.contains("ACTION_ENQUEUE"));
    assertTrue(recorder.contains("ACTION_FLUSH"));
    assertTrue(recorder.contains("ACTION_DISCARD"));
    assertTrue(recorder.contains("StarsectorSaveMarketDatasetDirectoryV1::datasetScopeRoot"));
    assertFalse(recorder.contains("failureReported"));
    assertFalse(recorder.contains("JSONObject"));
    assertFalse(recorder.contains("writeTextFileToCommon"));
    assertFalse(recorder.contains("MessageDigest"));
    assertTrue(plugin.contains("MarketDatasetRecorderV1.queueAfterRustMarketAdvance("));
    String afterSave = methodBody(plugin, "public void afterGameSave()");
    String beforeSave = methodBody(plugin, "public void beforeGameSave()");
    String saveFailed = methodBody(plugin, "public void onGameSaveFailed()");
    assertTrue(afterSave.contains("flushMarketDatasetAfterGameSave();"));
    assertFalse(beforeSave.contains("MarketDatasetRecorderV1"));
    assertFalse(saveFailed.contains("MarketDatasetRecorderV1"));
    assertTrue(plugin.contains("MarketDatasetRecorderV1.flushOnGameSave("));
    assertTrue(plugin.contains("MarketDatasetRecorderV1.discardPendingOnGameSave("));
    assertTrue(plugin.contains("SXB-DATASET-HOOK"));
    assertTrue(
        plugin.contains(
            "StarsectorCreditAmountDisplaySettings.loadMarketDatasetRecordingEnabled()"));
    assertFalse(
        plugin.contains(
            "boolean developerMode = SectorBourseDiagnosticLog.developerMode();\n"
                + "      if (!developerMode) {\n"
                + "        return;\n"
                + "      }\n"
                + "      StarsectorCampaignSessionV1 session = currentSession();"));
    assertTrue(lunaSettings.contains("String diagnostics = text.tab(\"Diagnostics\", \"诊断\");"));
    assertTrue(lunaSettings.contains("sxb_marketDatasetRecordingEnabled"));
    assertTrue(lunaSettings.contains("Record training datasets"));
    assertTrue(lunaSettings.contains("记录训练数据"));
    assertFalse(lunaSettings.contains("Performance"));
    assertFalse(lunaSettings.contains("sxb_header_performance"));
    assertFalse(lunaSettings.contains("sxb_maximumCatchUpTicksPerFrame"));
  }

  @Test
  void terminalExposesMarketLimitAndBasicStopThroughTheTicketFactory() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");

    assertTrue(dialog.contains("OPTION_LIMIT_BUY_ONE"));
    assertTrue(dialog.contains("OPTION_LIMIT_SELL_ONE"));
    assertTrue(dialog.contains("OPTION_STOP_SELL_ONE"));
    assertTrue(dialog.contains("CashOrderTicketFactoryV1.TicketType.LIMIT_BUY"));
    assertTrue(dialog.contains("CashOrderTicketFactoryV1.TicketType.LIMIT_SELL"));
    assertTrue(dialog.contains("CashOrderTicketFactoryV1.TicketType.STOP_SELL"));
    assertTrue(dialog.contains("CashOrderTicketFactoryV1.create("));
    assertFalse(dialog.contains("new OrderSubmissionCommandV1("));
  }

  @Test
  void terminalExposesShortOpenAndCoverThroughTypedProviders() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String factory =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/trading/"
                + "CashOrderTicketFactoryV1.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(factory.contains("OPEN_SHORT_MARKET"));
    assertTrue(factory.contains("OPEN_SHORT_LIMIT"));
    assertTrue(factory.contains("CLOSE_SHORT_MARKET"));
    assertTrue(factory.contains("CLOSE_SHORT_LIMIT"));
    assertTrue(factory.contains("LiveOperation.CREATE_CASH_ORDER_TICKET"));
    assertTrue(factory.contains("SxbOp134CreateCashOrderTicketRequestV1T"));
    assertFalse(factory.contains("BigDecimal"));
    assertFalse(factory.contains("RoundingMode"));
    assertFalse(factory.contains("switch (ticketType)"));
    assertTrue(dialog.contains("OPTION_TICKET_SHORT"));
    assertTrue(dialog.contains("OPTION_TICKET_COVER"));
    assertTrue(dialog.contains("commandProvider.previewOpenShort(command)"));
    assertTrue(dialog.contains("commandProvider.previewCloseShort(command)"));
    assertTrue(dialog.contains("commandProvider.submitOpenShort("));
    assertTrue(dialog.contains("commandProvider.submitCloseShort("));
    assertTrue(dialog.contains("positionAggregatesById.get(instrumentId)"));
    assertTrue(english.contains("\"sxb.ui.ticket.open_short\""));
    assertTrue(english.contains("\"sxb.ui.ticket.no_short_position\""));
    assertTrue(chinese.contains("\"sxb.ui.ticket.cover_short\""));
  }

  @Test
  void terminalRemovesCommodityPreviewAndCashSettlementCommands() throws IOException {
    String launcher =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalLauncher.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertFalse(launcher.contains("previewCommodityOpen("));
    assertFalse(launcher.contains("previewCommodityClose("));
    assertFalse(launcher.contains("openCommodityPosition("));
    assertFalse(launcher.contains("closeCommodityPosition("));
    assertFalse(launcher.contains("readCommodityBook("));
    assertFalse(dialog.contains("OPTION_COMMODITY_PREVIEW_OPEN"));
    assertFalse(dialog.contains("OPTION_COMMODITY_PREVIEW_CLOSE"));
    assertFalse(dialog.contains("previewCommodityOpen("));
    assertFalse(dialog.contains("previewCommodityClose("));
    assertFalse(dialog.contains("openCommodityPosition("));
    assertFalse(dialog.contains("closeCommodityPosition("));
    assertFalse(dialog.contains("readCommodityBook("));
    assertFalse(dialog.contains("ProductQuoteUiProvider"));
    assertFalse(dialog.contains("DividendUiProvider"));
    assertTrue(english.contains("\"sxb.ui.commodity.preview_open\""));
    assertTrue(chinese.contains("\"sxb.ui.commodity.preview_close\""));
  }

  @Test
  void terminalUsesBoundedWorkspacePagesAndSeparatesCommandSurfaces() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(dialog.contains("import org.sectorbourse.ui.NavigationState;"));
    assertTrue(dialog.contains("import org.sectorbourse.ui.WorkspaceId;"));
    assertTrue(dialog.contains("static final String OPTION_WORKSPACE_PREFIX"));
    assertTrue(dialog.contains("static final String OPTION_WORKSPACE_BACK"));
    assertTrue(dialog.contains("NavigationState.initial("));
    assertTrue(
        dialog.contains("WorkspaceId.canonicalForNavigation(displaySettings.initialWorkspace())"));
    assertTrue(dialog.contains("displaySettings.canNavigateTo(target)"));
    assertTrue(dialog.contains("displaySettings.canNavigateTo(workspace)"));
    assertTrue(dialog.contains("parseWorkspace(workspaceId)"));
    assertTrue(dialog.contains("navigation = navigation.back()"));
    assertTrue(dialog.contains("addWorkspaceOptions(options)"));
    assertTrue(dialog.contains("renderMarketDirectory("));
    assertTrue(dialog.contains("navigation.current() == WorkspaceId.INSTRUMENT"));
    assertTrue(dialog.contains("navigation.current() == WorkspaceId.ACCOUNT"));
    assertTrue(dialog.contains("navigation.current() == WorkspaceId.ORDERS"));
    assertTrue(dialog.contains("renderCompanyResearch("));
    assertTrue(dialog.contains("CompanyLifecycleTerminalStatusReadViewV1"));
    assertTrue(dialog.contains("renderCompanyLifecycle("));
    assertTrue(dialog.contains("renderRecentFills("));
    assertTrue(dialog.contains("snapshot.account().recentFills()"));
    assertTrue(english.contains("\"sxb.ui.workspace.current\""));
    assertTrue(chinese.contains("\"sxb.ui.workspace.current\""));
    assertTrue(english.contains("\"sxb.ui.workspace.back\""));
    assertTrue(chinese.contains("\"sxb.ui.workspace.back\""));
    assertTrue(english.contains("\"sxb.ui.company.subject\""));
    assertTrue(chinese.contains("\"sxb.ui.company.subject\""));
    assertTrue(english.contains("\"sxb.ui.company.lifecycle_status\""));
    assertTrue(chinese.contains("\"sxb.ui.company.lifecycle_status\""));
    assertTrue(english.contains("\"sxb.ui.company.settlement_blocked_orders\""));
    assertTrue(chinese.contains("\"sxb.ui.company.settlement_blocked_orders\""));
    assertTrue(english.contains("\"sxb.ui.orders.realized_pnl\""));
    assertTrue(chinese.contains("\"sxb.ui.orders.realized_pnl\""));
  }

  @Test
  void companyResearchUsesSelectableRealCompaniesAndPublicSignals() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String companyFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyResearchFixtureContentV1.java");
    String companyPresenter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationPresenterV1.java");
    String companyInput =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalSessionInputV1.java");
    String companyState =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationStateV1.java");

    assertTrue(dialog.contains("workspace == WorkspaceId.COMPANY_RESEARCH"));
    assertTrue(dialog.contains("buildWorkstationCompanyList("));
    assertTrue(dialog.contains("updateWorkstationCompanyRows()"));
    assertTrue(dialog.contains("companyInstrumentIds("));
    assertTrue(dialog.contains("OPTION_SELECT_MARKET_PREFIX + instrumentId"));
    assertTrue(dialog.contains("companyNewsBoardContent("));
    assertTrue(dialog.contains("participantContext().get().sourceSignals()"));
    assertTrue(dialog.contains("companySignalKindText("));
    assertTrue(preview.contains("PreviewCompanyRailV1.draw("));
    assertTrue(preview.contains("CompanyResearchFixtureContentV1.content("));
    assertTrue(companyFixture.contains("公司资讯"));
    assertFalse(companyFixture.contains("NO_OP"));
    assertFalse(companyFixture.contains("() -> {}"));
    assertTrue(companyFixture.contains("actionSink.accept(\"company.research.tab\")"));
    assertTrue(companyFixture.contains("actionSink.accept(\"sxb.company.news.filter:\" + id)"));
    assertTrue(companyFixture.contains("actionSink.accept(\"sxb.company.news.open:\" + id)"));
    assertTrue(companyPresenter.contains("OPTION_COMPANY_NEWS_FILTER_PREFIX + kind.id()"));
    assertTrue(companyPresenter.contains("OPTION_COMPANY_NEWS_OPEN_PREFIX + checked"));
    assertTrue(
        companyPresenter.contains(
            "buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_RESEARCH_TAB)"));
    assertTrue(companyState.contains("OPTION_COMPANY_NEWS_CLOSE"));
    assertTrue(companyInput.contains("startsWith(OPTION_COMPANY_NEWS_FILTER_PREFIX)"));
    assertTrue(companyInput.contains("startsWith(OPTION_COMPANY_NEWS_OPEN_PREFIX)"));
    assertTrue(companyInput.contains("OPTION_COMPANY_NEWS_CLOSE.equals(optionData)"));
    assertFalse(dialog.contains("Seat reserved / unassigned"));
    assertFalse(dialog.contains("signal.sourceId()"));
    assertTrue(english.contains("\"sxb.ui.company.list_title\""));
    assertTrue(chinese.contains("\"sxb.ui.company.list_title\""));
    assertTrue(english.contains("\"sxb.ui.company.news_title\""));
    assertTrue(chinese.contains("\"sxb.ui.company.news_title\""));
    assertTrue(english.contains("\"sxb.ui.company.operating_metrics\""));
    assertTrue(chinese.contains("\"sxb.ui.company.operating_metrics\""));
    assertFalse(english.contains("\"sxb.ui.company.signal_balance_title\""));
    assertFalse(chinese.contains("\"sxb.ui.company.signal_balance_title\""));
    assertTrue(english.contains("\"sxb.ui.company.current_drivers_title\""));
    assertTrue(chinese.contains("\"sxb.ui.company.current_drivers_title\""));
  }

  @Test
  void companyBodyRuntimeAndPreviewUseSharedRetainedView() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String companyFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyResearchFixtureContentV1.java");
    String workspaceBody = methodBody(dialog, "private void buildSecondaryWorkspaceContent(");
    String previewMain = methodBody(preview, "private static void drawSecondaryMain(");

    assertTrue(workspaceBody.contains("buildCompanyResearchView("));
    assertFalse(workspaceBody.contains("renderWorkstationCompanyMain("));
    assertTrue(dialog.contains("new CompanyResearchViewV1("));
    assertTrue(dialog.contains("companyResearchUiRoot.dispatchInput(normalized)"));
    assertTrue(dialog.contains("companyResearchView.findNewsCard("));
    assertTrue(previewMain.contains("drawCompanyResearchView("));
    assertFalse(previewMain.contains("drawCompanyMain("));
    assertFalse(previewMain.contains("drawCompanyResearchTabs("));
    assertTrue(preview.contains("new CompanyResearchViewV1("));
    assertTrue(preview.contains("CompanyResearchFixtureContentV1.content("));
    assertTrue(companyFixture.contains("CompanyResearchContentV1.newsBoard("));
    String companyView =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyResearchViewV1.java");
    assertTrue(companyView.contains("new CompanyNewsBoardViewV1("));
    assertTrue(companyView.contains("newsBoardView.scrollView()"));
  }

  @Test
  void ordersAccountTraysAndStaleInspectorUseSharedRetainedDataView() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String workspaceBody = methodBody(dialog, "private void buildSecondaryWorkspaceContent(");
    String ticketBody = methodBody(dialog, "private void buildWorkstationTicket(");

    assertTrue(dialog.contains("new ReadOnlyDataViewV1("));
    assertTrue(dialog.contains("ordersPageContent("));
    assertTrue(dialog.contains("accountPageContent("));
    assertFalse(dialog.contains("activityTrayContent("));
    assertTrue(dialog.contains("accountActivityContent("));
    assertTrue(dialog.contains("staleInspectorContent("));
    assertTrue(workspaceBody.contains("buildReadOnlyDataView("));
    assertFalse(workspaceBody.contains("renderWorkstationOrdersMain("));
    assertFalse(workspaceBody.contains("renderWorkstationAccountMain("));
    assertFalse(dialog.contains("buildWorkstationBlotter("));
    assertTrue(ticketBody.contains("buildStaleInspectorView("));
    assertFalse(dialog.contains("private void renderWorkstationOrdersMain("));
    assertFalse(dialog.contains("private void renderWorkstationAccountMain("));
    assertFalse(dialog.contains("private void renderAccountActivity("));
    assertFalse(dialog.contains("private void buildUnifiedActivityTray("));
    assertFalse(dialog.contains("private void buildStaleInspectorSnapshot("));
    assertTrue(preview.contains("PreviewReadOnlyDataV1.draw("));
    assertTrue(preview.contains("new OrdersDashboardViewV1("));
    assertTrue(preview.contains("new OrdersInspectorViewV1("));
    assertTrue(preview.contains("OrdersFixtureContentV1.dashboard("));
    assertTrue(preview.contains("OrdersFixtureContentV1.inspector("));
    assertFalse(preview.contains("PreviewReadOnlyDataV1.ordersContent("));
    assertTrue(preview.contains("PreviewReadOnlyDataV1.drawAccountDashboard("));
    assertTrue(preview.contains("PreviewReadOnlyDataV1.drawAccountCalendar("));
    assertTrue(preview.contains("PreviewReadOnlyDataV1.drawStaleInspector("));
    assertFalse(preview.contains("PreviewReadOnlyDataV1.secondaryTrayContent("));
    assertFalse(preview.contains("private static void drawOrdersMain("));
    assertFalse(preview.contains("private static void drawAccountMain("));
    assertFalse(preview.contains("private static void drawStaleInspector("));
  }

  @Test
  void ticketsInputsAndSlidersUseSharedRetainedViewsInRuntimeAndPreview() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/" + "TradingWorkstationPreview.java");
    String controls =
        read("tools/ui_preview/org/sectorbourse/preview/" + "PreviewTradingControlsV1.java");
    String tradingFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingFormFixtureContentV1.java");
    String ticket =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingTicketViewV1.java");
    String form =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingFormViewV1.java");

    assertTrue(dialog.contains("new TradingTicketViewV1("));
    assertTrue(dialog.contains("new TradingPanelViewV1("));
    assertTrue(dialog.contains("new TradingFormContentV1("));
    assertTrue(dialog.contains("new NumericInputModalV1("));
    assertFalse(dialog.contains("new RetainedTradingSliderPlugin("));
    assertTrue(dialog.contains("new TradingOverlayPanelV1("));
    assertTrue(dialog.contains("new RetainedOverlayHostPlugin("));
    assertTrue(ticket.contains("TradingPositionCardViewV1"));
    assertTrue(ticket.contains("TradingFormViewV1"));
    assertTrue(form.contains("new TradingSliderV1("));
    assertFalse(dialog.contains("MarginLeverageSliderPlugin"));
    assertFalse(dialog.contains("PositionCloseSliderPlugin"));
    assertFalse(dialog.contains("ExitPlanPercentSliderPlugin"));
    assertFalse(dialog.contains("ExitPlanRatioSliderPlugin"));
    assertFalse(dialog.contains("new TextInputFieldPluginV1("));
    assertTrue(preview.contains("PreviewTradingControlsV1.drawTicket("));
    assertTrue(preview.contains("new OrdersInspectorViewV1("));
    assertFalse(preview.contains("PreviewTradingControlsV1.drawOrderSide("));
    assertTrue(preview.contains("PreviewTradingControlsV1.drawWalletTicket("));
    assertTrue(preview.contains("PreviewTradingControlsV1.drawNumericInputModal("));
    assertTrue(preview.contains("PreviewTradingControlsV1.drawExitPlanModal("));
    assertFalse(preview.contains("PreviewTradingControlsV1.drawMarketPeriodMenu("));
    assertFalse(preview.contains("private static void drawTicket("));
    assertFalse(preview.contains("private static void drawExitPlanModal("));
    assertTrue(controls.contains("new TradingTicketViewV1("));
    assertFalse(controls.contains("drawOrderSide("));
    assertTrue(controls.contains("new NumericInputModalV1("));
    assertTrue(controls.contains("new TradingOverlayPanelV1("));
    assertTrue(controls.contains("TradingFormFixtureContentV1.ticket("));
    assertTrue(controls.contains("TradingFormFixtureContentV1.exitPlan("));
    assertTrue(controls.contains("TradingFormFixtureContentV1.numericInputDeposit("));
    assertTrue(tradingFixture.contains("new TradingFormContentV1.SliderSpecV1("));
  }

  @Test
  void companyPublicNewsUsesSharedRetainedTable() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String method = methodBody(dialog, "CompanyResearchContentV1 companyNewsBoardContent(");
    String feedBlockMethod =
        methodBody(dialog, "CompanyResearchContentV1.NewsFeedBlockV1 companyNewsFeedBlock(");
    String cardMethod = methodBody(dialog, "CompanyResearchContentV1.NewsCardV1 companyNewsCard(");
    String reportMethod =
        methodBody(dialog, "CompanyResearchContentV1.NewsCardV1 companyReportCard(");
    String reportAppendMethod = methodBody(dialog, "void appendCompanyReportCards(");
    String pressure = methodBody(dialog, "private String companySignalPressureText(");
    String archivedPressure = methodBody(dialog, "private String archivedSignalPressureText(");
    String feedMethod = methodBody(dialog, "private CompanyNewsFeedV1.FeedV1 companyNewsFeed(");
    String header = methodBody(dialog, "private void renderCompanyHeader(");
    String newsFeed =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "CompanyNewsFeedV1.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String companyFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyResearchFixtureContentV1.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(feedBlockMethod.contains("CompanyResearchContentV1.NewsCardV1"));
    assertTrue(feedBlockMethod.contains("CompanyResearchContentV1.newsFeed("));
    assertTrue(feedBlockMethod.contains("newsCardGameDay("));
    assertTrue(reportMethod.contains("CompanyNewsCopyV1.resolveReport("));
    assertTrue(reportAppendMethod.contains("companyFinancialForDisplay("));
    assertTrue(reportAppendMethod.contains("closedQuarterBars("));
    assertTrue(reportAppendMethod.contains("periodFinancialsFromBars("));
    assertTrue(reportAppendMethod.contains("addedCombinedReport"));
    assertFalse(reportAppendMethod.contains("half_2"));
    assertTrue(cardMethod.contains("companyNewsImportance("));
    assertTrue(newsFeed.contains("StarsectorCompanyNewsProjectionV1.INSTANCE.project("));
    assertTrue(pressure.contains("signal.effectivePressureDeltaBps().minorUnits()"));
    assertTrue(pressure.contains("archivedSignalPressureText("));
    assertTrue(archivedPressure.contains("BigDecimal.valueOf(effectiveMinorUnits, 6)"));
    assertTrue(cardMethod.contains("companySignalKindText(signal.get().kind())"));
    assertTrue(cardMethod.contains("if (editorial != null)"));
    assertTrue(newsFeed.contains("StarsectorCompanyNewsProjectionV1.INSTANCE.projectWithHistory("));
    assertFalse(newsFeed.contains("Collections.sort"));
    assertFalse(newsFeed.contains("signal.sourceDay()"));
    assertTrue(cardMethod.contains("companySignalPressureText(signal)"));
    assertTrue(cardMethod.contains("companySignalDirectionText(pressure)"));
    assertTrue(cardMethod.contains("KindV1.ARCHIVED_SIGNAL"));
    assertTrue(cardMethod.contains("KindV1.LIFECYCLE_EVENT"));
    assertTrue(feedMethod.contains("projectWithHistory("));
    assertTrue(feedMethod.contains("companyNewsArchiveForDisplay()"));
    assertTrue(method.contains("session.companyNewsFilter"));
    assertTrue(method.contains("companyNewsFeedBlock("));
    assertTrue(method.contains("CompanyResearchContentV1.newsBoard("));
    assertTrue(method.contains("builtCards.cards()"));
    assertFalse(method.contains("newsPageCapacity("));
    assertFalse(method.contains("companySignalDirectionText(signal)"));
    assertFalse(english.contains("\"sxb.ui.company.news_confidence\""));
    assertFalse(chinese.contains("\"sxb.ui.company.news_confidence\""));
    assertTrue(header.contains("currentSessionReturnSummary("));
    assertTrue(header.contains("marketReturnSummary("));
    assertTrue(header.contains("snapshot().bid()"));
    assertTrue(preview.contains("CompanyResearchFixtureContentV1.content("));
    assertTrue(companyFixture.contains("CompanyResearchContentV1.newsBoard("));
  }

  @Test
  void signalBalanceIsSharedByCompanyResearchAndTradingTickets() throws IOException {
    String framework =
        "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/";
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String ticketPreview =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewTradingControlsV1.java");
    String tradingFixture = read(framework + "TradingFormFixtureContentV1.java");

    assertTrue(read(framework + "CompanyResearchViewV1.java").contains("new SignalBalanceViewV1("));
    assertTrue(read(framework + "TradingFormViewV1.java").contains("new SignalBalanceViewV1("));
    assertTrue(read(framework + "TradingFormContentV1.java").contains("SignalBalanceBlockV1"));
    assertTrue(read(framework + "CompanyResearchContentV1.java").contains("SignalBalanceBlockV1"));
    String shared = read(framework + "SignalBalanceViewV1.java");
    assertTrue(shared.contains("colors.positive()"));
    assertTrue(shared.contains("colors.negative()"));
    assertFalse(shared.contains("bullishLabel"));
    assertFalse(shared.contains("bearishLabel"));
    assertFalse(shared.contains("detail()"));
    assertFalse(shared.contains("drawText"));
    assertTrue(dialog.contains("tradingSignalBalanceBlock(market)"));
    assertTrue(ticketPreview.contains("TradingFormFixtureContentV1.ticket("));
    assertTrue(tradingFixture.contains("TradingFormContentV1.signalBalance("));
  }

  @Test
  void terminalUsesOwnerThreadWalletShortTransactionsForDepositsAndWithdrawals()
      throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String provider =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingCommandProvider.java");
    String launcher =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalLauncher.java");

    assertTrue(dialog.contains("OPTION_DEPOSIT_ONE_THOUSAND"));
    assertTrue(dialog.contains("OPTION_WITHDRAW_ONE_THOUSAND"));
    assertTrue(dialog.contains("WalletShortTransactionModeV1.DEPOSIT"));
    assertTrue(dialog.contains("WalletShortTransactionModeV1.WITHDRAWAL"));
    assertTrue(dialog.contains("commandProvider.executeWalletTransaction("));
    assertFalse(dialog.contains("WalletSagaCommand"));
    assertFalse(dialog.contains("recoverWallet("));
    assertFalse(dialog.contains("runtime.get().ledgerTick()"));
    assertTrue(dialog.contains("committedRevisionKeyFor("));
    assertTrue(dialog.contains("snapshot, StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID"));
    assertFalse(
        Files.exists(
            PROJECT_ROOT.resolve(
                "src/main/java/org/sectorbourse/modules/market/"
                    + "MarketLedgerTickMapperV1.java")));
    assertTrue(dialog.contains("tradingSettings.walletWithdrawalCredits()"));
    assertTrue(dialog.contains("walletNeedsAttention(result.get())"));
    assertTrue(
        provider.contains("Optional<WalletShortTransactionResultV1> executeWalletTransaction("));
    assertTrue(
        launcher.contains(
            "SectorBourseModPlugin.executeWalletTransaction(mode, amount, requestId)"));
  }

  @Test
  void terminalUsesCustomNumericDialogsForAmountsQuantitiesAndPrices() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String numericDialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "PlayerNumericInputDialog.java");
    String factory =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/trading/"
                + "CashOrderTicketFactoryV1.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(dialog.contains("OPTION_CUSTOM_MARKET_BUY"));
    assertTrue(dialog.contains("OPTION_CUSTOM_LIMIT_SELL"));
    assertTrue(dialog.contains("OPTION_CUSTOM_DEPOSIT"));
    assertTrue(dialog.contains("showCustomVisualDialog"));
    assertTrue(dialog.contains("NumericInputTarget.CREDITS_DEPOSIT"));
    assertTrue(dialog.contains("NumericInputTarget.CREDITS_WITHDRAW"));
    assertTrue(dialog.contains("PLAYER_NUMERIC_INPUT.parseCredits"));
    assertTrue(dialog.contains("PLAYER_NUMERIC_INPUT.parseQuantity"));
    assertTrue(dialog.contains("PLAYER_NUMERIC_INPUT.parsePrice"));
    assertTrue(dialog.contains("CashOrderTicketFactoryV1.createCustom"));
    assertTrue(numericDialog.contains("implements CustomVisualDialogDelegate"));
    assertTrue(numericDialog.contains("TextInputFieldPluginV1"));
    assertFalse(numericDialog.contains(".addTextField("));
    assertTrue(numericDialog.contains("TwoValueConfirmHandler"));
    assertTrue(factory.contains("createCustom("));
    assertTrue(english.contains("\"sxb.ui.order.custom_market_buy\""));
    assertTrue(english.contains("\"sxb.ui.input.price_prompt\""));
    assertTrue(english.contains("\"sxb.ui.input.order_ticket_title\""));
    assertTrue(chinese.contains("\"sxb.ui.order.custom_market_buy\""));
    assertTrue(chinese.contains("\"sxb.ui.input.price_prompt\""));
    assertTrue(chinese.contains("\"sxb.ui.input.order_ticket_title\""));
  }

  @Test
  void watchlistRowsCanToggleAndPersistWithoutCompanyIds() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");

    assertTrue(dialog.contains("WatchlistToggleViewV1"));
    assertTrue(dialog.contains("marketWatchToggleUiRoot.dispatchInput("));
    assertTrue(dialog.contains("GlyphButton.Kind.MINUS"));
    assertTrue(dialog.contains("GlyphButton.Kind.PLUS"));
    assertTrue(dialog.contains("toggleWatchlistInstrument("));
    assertTrue(dialog.contains("loadWatchlistPreference()"));
    assertTrue(dialog.contains("saveWatchlistPreference()"));
    assertFalse(dialog.contains("sxb.ui.company.id"));
    assertTrue(dialog.contains("listRowsY + rowIndex * 22f"));
    assertTrue(dialog.contains("marketScreenerUiRoot"));
  }

  @Test
  void marketRowsSwitchBetweenRealReturnPeriods() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewCompanyRail =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewCompanyRailV1.java");
    String companyRailFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyRailFixtureContentV1.java");
    String previewData =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewReadOnlyDataV1.java");
    String diagnosticsFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "DiagnosticsFixtureContentV1.java");
    String headerFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "WorkstationHeaderFixtureContentV1.java");
    String staleFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "StaleInspectorFixtureContentV1.java");
    String accountFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "AccountFixtureContentV1.java");
    String accountInput =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalSessionInputV1.java");
    String accountView =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "AccountDashboardViewV1.java");
    String accountCalendarView =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "AccountCalendarViewV1.java");
    String ordersDashboardView =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "OrdersDashboardViewV1.java");
    String positionPresenter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationPresenterV1.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(dialog.contains("OPTION_MARKET_PERIOD_CYCLE"));
    assertTrue(dialog.contains("marketPerformancePeriod.next()"));
    assertTrue(dialog.contains("cycleMarketPerformancePeriod()"));
    assertTrue(
        dialog.contains("marketPerformancePeriodText(session.marketPerformancePeriod) + \" >\""));
    assertFalse(dialog.contains("SELECT RETURN PERIOD"));
    assertTrue(dialog.contains("OPTION_MARKET_SORT_CHANGE"));
    assertTrue(dialog.contains("OPTION_MARKET_SORT_MARKET_CAP"));
    assertTrue(dialog.contains("OPTION_MARKET_GROUP_FACTION"));
    assertTrue(dialog.contains("OPTION_COMPANY_SEARCH_APPLY"));
    assertTrue(dialog.contains("OPTION_COMPANY_FACTION_CYCLE"));
    assertTrue(dialog.contains("OPTION_COMPANY_INDUSTRY_CYCLE"));
    assertTrue(dialog.contains("OPTION_COMPANY_STATUS_CYCLE"));
    assertTrue(dialog.contains("OPTION_COMPANY_CLEAR_FILTERS"));
    assertTrue(dialog.contains("OPTION_ORDER_FILTER_CYCLE"));
    assertTrue(dialog.contains("OPTION_SELECT_ORDER_PREFIX"));
    assertTrue(dialog.contains("OPTION_ACCOUNT_ACTIVITY_PREFIX"));
    assertTrue(dialog.contains("filteredOrders("));
    assertTrue(dialog.contains("selectedOrderId"));
    assertTrue(dialog.contains("accountActivityMode"));
    assertTrue(dialog.contains("workstationAccountLine("));
    assertTrue(dialog.contains("workstationTradingLine("));
    assertTrue(dialog.contains("workstationDataStateText()"));
    assertTrue(dialog.contains("sxb.ui.runtime.total_liabilities"));
    assertTrue(dialog.contains("sxb.ui.risk.loan"));
    assertTrue(dialog.contains("risk.riskBuffer()"));
    assertTrue(dialog.contains("marketGroupByFaction"));
    assertTrue(dialog.contains("companySearchState.query()"));
    assertTrue(dialog.contains("companyFactionFilterId"));
    assertTrue(dialog.contains("companyIndustryFilterId"));
    assertTrue(dialog.contains("sessionMarketProjection(snapshot)"));
    assertFalse(dialog.contains("MarketPeriodReturnProjectionV1.referencePriceRaw("));
    assertTrue(dialog.contains("marketPerformancePeriod"));
    assertTrue(dialog.contains("readPriceHistoryDirect(instrumentId)"));
    assertTrue(dialog.contains("saveMarketPerformancePeriodPreference()"));
    assertTrue(previewCompanyRail.contains("CompanyRailFixtureContentV1.create("));
    assertTrue(previewCompanyRail.contains("CompanyRailFixtureContentV1.popover("));
    assertTrue(companyRailFixture.contains("\"势力\""));
    assertTrue(companyRailFixture.contains("\"行业\""));
    assertTrue(companyRailFixture.contains("\"状态\""));
    assertTrue(companyRailFixture.contains("搜索公司、行业或势力"));
    String previewOrders =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "OrdersFixtureContentV1.java");
    assertTrue(previewOrders.contains("\"搜索公司 / 类型\""));
    assertTrue(previewOrders.contains("\"活动\""));
    assertTrue(previewOrders.contains("\"历史\""));
    assertTrue(previewOrders.contains("new OrdersDashboardContentV1.OrderCardV1("));
    assertFalse(previewOrders.contains("() -> {}"));
    assertTrue(previewOrders.contains("actions.accept(\"sxb.orders.history.toggle\")"));
    assertTrue(previewOrders.contains("actions.accept(\"sxb.orders.filter.\" + filterId)"));
    // 账户活动标签只保留在生产夹具；预览侧不得再写第二份账本/风险内容。
    assertTrue(accountFixture.contains("账本流水"));
    assertTrue(accountFixture.contains("风险事件"));
    assertFalse(accountFixture.contains("noOp"));
    assertTrue(accountFixture.contains("sxb.account.position.select:"));
    assertTrue(accountFixture.contains("sxb.account.calendar.day:"));
    assertTrue(accountFixture.contains("sxb.wallet.amount.input"));
    assertTrue(accountView.contains("bindControl(rowsNode, \"@account-position-row\")"));
    assertTrue(accountCalendarView.contains("\"@account-calendar-month-grid\""));
    assertTrue(accountCalendarView.contains("\"@account-calendar-year-grid\""));
    String accountInspector =
        methodBody(dialog, "AccountInspectorContentV1 accountInspectorContent(");
    assertTrue(accountInspector.contains("AccountCalendarWindowV1.UNINITIALIZED_DAY"));
    assertTrue(accountInspector.contains("compactWindow.monthStartDay()"));
    assertFalse(
        accountInspector.contains("session().accountCalendarCycle"),
        "compact account calendar must auto-follow the current game month");
    assertTrue(ordersDashboardView.contains("\"@orders-card-select\""));
    assertTrue(positionPresenter.contains("OPTION_ACCOUNT_POSITION_SELECT_PREFIX"));
    assertTrue(accountInput.contains("startsWith(OPTION_ACCOUNT_POSITION_SELECT_PREFIX)"));
    assertTrue(accountInput.contains("selectedAccountPositionRowId = instrumentId"));
    assertTrue(preview.contains("WorkstationHeaderFixtureContentV1.create("));
    assertTrue(headerFixture.contains("总负债"));
    assertTrue(headerFixture.contains("可用保证金"));
    assertTrue(previewData.contains("DiagnosticsFixtureContentV1.page("));
    assertTrue(previewData.contains("StaleInspectorFixtureContentV1.create("));
    assertTrue(staleFixture.contains("数据暂不可用 / 已暂停交易"));
    assertTrue(staleFixture.contains("实时数据暂不可用，交易已暂停。"));
    assertTrue(diagnosticsFixture.contains("数据 已提交"));
    assertTrue(preview.contains("workspace == Workspace.ACCOUNT"));
    assertTrue(english.contains("\"sxb.ui.market.period.half_year\""));
    assertTrue(chinese.contains("\"sxb.ui.market.period.half_year\""));
    assertTrue(english.contains("\"sxb.ui.company.search.placeholder\""));
    assertTrue(chinese.contains("\"sxb.ui.company.search.placeholder\""));
    assertTrue(english.contains("\"sxb.ui.orders.filter\""));
    assertTrue(chinese.contains("\"sxb.ui.orders.selected\""));
    assertTrue(dialog.contains("OPTION_ORDER_HISTORY_TOGGLE"));
    assertTrue(dialog.contains("snapshot.terminalOrders()"));
    assertTrue(english.contains("\"sxb.ui.orders.history\""));
    assertTrue(chinese.contains("\"sxb.ui.orders.select_history_prompt\""));
    assertTrue(dialog.contains("orderReasonText("));
    assertTrue(english.contains("\"sxb.ui.order.reason.insufficient_cash\""));
    assertTrue(chinese.contains("\"sxb.ui.order.reason.recovery\""));
    assertTrue(english.contains("\"sxb.ui.account.activity\""));
    assertTrue(chinese.contains("\"sxb.ui.account.activity.risk\""));
  }

  @Test
  void terminalCanSwitchNewOrdersBetweenDayAndGtc() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");

    assertTrue(dialog.contains("OPTION_TOGGLE_TIME_IN_FORCE"));
    assertTrue(dialog.contains("this.orderTimeInForce = tradingSettings.defaultTimeInForce()"));
    assertTrue(dialog.contains("orderTimeInForce == TimeInForce.GTC ? TimeInForce.DAY"));
    assertTrue(dialog.contains("orderTimeInForce,"));
  }

  @Test
  void nativeWorkstationExposesAuditableTimeEditAndLocalizedValidityControls() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String clock =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                + "StarsectorMarketClockScript.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(dialog.contains("logUiSummary(\"action="));
    assertTrue(dialog.contains("unhandled action="));
    assertTrue(dialog.contains("OPTION_TICKET_QUANTITY_MINUS"));
    assertTrue(dialog.contains("OPTION_TICKET_QUANTITY_PLUS"));
    assertTrue(dialog.contains("OPTION_TICKET_PRICE_MINUS"));
    assertTrue(dialog.contains("OPTION_TICKET_PRICE_PLUS"));
    assertTrue(dialog.contains("adjustTicketQuantity("));
    assertTrue(dialog.contains("adjustConditionalPrice("));
    assertFalse(dialog.contains("workstationClockLine()"));
    assertFalse(dialog.contains("marketSessionLine()"));
    assertTrue(clock.contains("[SXB][CLOCK] Rust market clock advancement failed closed."));
    assertFalse(clock.contains("[SXB][CLOCK] Market progress day="));
    assertTrue(english.contains("\"sxb.ui.ticket.tif.day\""));
    assertTrue(english.contains("\"sxb.ui.ticket.tif.gtc\""));
    assertTrue(chinese.contains("当日有效"));
    assertTrue(chinese.contains("撤单前有效"));
  }

  @Test
  void unifiedAcceptanceSeparatesAutomaticAndManualEvidence() throws IOException {
    String tools =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "StarsectorTerminalTestTools.java");
    String host =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TerminalTestToolHost.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(host.contains("activeScenarioSummary()"));
    assertTrue(tools.contains("runFullAcceptance()"));
    assertTrue(tools.contains("report.write()"));
    assertTrue(tools.contains("report.summary()"));
    assertTrue(tools.contains("CheckStatusV1.MANUAL"));
    assertFalse(tools.contains("missingParticipantContext"));
    assertTrue(english.contains("\"sxb.ui.test.full_acceptance_result\""));
    assertTrue(chinese.contains("\"sxb.ui.test.full_acceptance_result\""));
  }

  @Test
  void diagnosticWorkspaceExportsCommittedSnapshotWithoutWritingSaveState() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String bundle =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TerminalUiDiagnosticBundle.java");
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    String command = read("src/main/java/org/sectorbourse/diagnostics/DiagnosticCommandV1.java");
    String report = read("src/main/java/org/sectorbourse/diagnostics/DiagnosticReportV1.java");
    String compact =
        read("src/main/java/org/sectorbourse/diagnostics/CompactFailureDiagnosticV1.java");
    String bridge =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "SectorBourseNativeBridge.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(dialog.contains("OPTION_EXPORT_DIAGNOSTICS"));
    assertTrue(dialog.contains("navigation.current() == WorkspaceId.DIAGNOSTICS"));
    assertTrue(dialog.contains("TerminalUiDiagnosticBundle.export("));
    assertTrue(bundle.contains("public static synchronized boolean export("));
    assertTrue(bundle.contains("PersistenceStatusSummaryV1 persistence"));
    assertTrue(bundle.contains("captureManualExport("));
    assertTrue(bundle.contains("captureUiWarning("));
    assertFalse(bundle.contains("latest-issue.json"));
    assertFalse(bundle.contains("writeTextFileToCommon"));
    assertFalse(bundle.contains("JSONObject"));
    assertTrue(plugin.contains("executeDiagnosticCommand(String commandLine)"));
    assertTrue(plugin.contains("DiagnosticCommandV1.parse(commandLine)"));
    assertTrue(plugin.contains("DiagnosticReportV1.render("));
    assertTrue(plugin.contains("captureManualExport("));
    assertFalse(plugin.contains("writeTextFileToCommon(path, report)"));
    assertFalse(plugin.contains("DiagnosticCommandV1.REPAIR"));
    assertTrue(bridge.contains("LiveOperation.RESOLVE_DIAGNOSTICS"));
    assertTrue(bridge.contains("DiagnosticCommandV1.bindNativeTransport("));
    assertTrue(command.contains("SxbDiagnosticReportRequestV1KindV1.ParseCommand"));
    assertTrue(command.contains("SxbDiagnosticReportRequestV1KindV1.CommandUsage"));
    assertFalse(command.contains("trim().toLowerCase"));
    assertFalse(command.contains("sxb check | sxb dump"));
    assertTrue(report.contains("SxbDiagnosticReportRequestV1KindV1.RenderReport"));
    assertFalse(report.contains("persistence_status="));
    assertTrue(compact.contains("SxbDiagnosticReportRequestV1KindV1.FormatFailure"));
    assertFalse(compact.contains("SXB1|E="));
    assertFalse(compact.contains("0x100000001b3"));
    assertFalse(report.contains("SAVE_BUDGET_JAVA_CHARS"));
    assertFalse(report.contains("PersistenceBudgetStatusV1"));
    assertFalse(report.contains("LoadOutcome"));
    assertTrue(english.contains("\"sxb.diagnostic.export.success\""));
    assertTrue(chinese.contains("\"sxb.diagnostic.export.success\""));
  }

  @Test
  void terminalProvidesWholePositionExitTicketsOnlyFromCommittedLots() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");

    assertTrue(dialog.contains("OPTION_SELL_ALL_MARKET"));
    assertTrue(dialog.contains("OPTION_SELL_ALL_LIMIT"));
    assertTrue(dialog.contains("OPTION_STOP_ALL"));
    assertTrue(dialog.contains("sessionPresenterProjection(current.get())"));
    assertTrue(dialog.contains("sellableLongUnits"));
    assertTrue(dialog.contains("submitSellAll("));
  }

  @Test
  void marketRuntimeSettingsKeepInternalLiquidityOutOfPlayerSettings() throws IOException {
    String settings = read("mod/sector_bourse/data/config/sector_bourse/settings.json");
    String loader =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "StarsectorMarketRuntimeSettings.java");

    assertTrue(settings.contains("\"multiInstrumentEnabled\": true"));
    assertTrue(settings.contains("\"maximumInstrumentCount\": 100"));
    assertTrue(settings.contains("\"ticksPerDay\": 1"));
    assertTrue(settings.contains("\"maximumCatchUpTicksPerFrame\": 4"));
    assertFalse(settings.contains("\"executionDifficulty\""));
    assertFalse(settings.contains("\"dailyTurnoverPercent\""));
    assertFalse(settings.contains("\"playerParticipationPercent\""));
    assertFalse(settings.contains("\"defaultSpreadPercent\""));
    assertTrue(loader.contains("\"data/config/sector_bourse/settings.json\""));
    assertTrue(loader.contains("LunaSettingsBridge.load"));
    assertTrue(
        loader.contains(
            "StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveMarketRuntime"));
    assertFalse(loader.contains("\"multiInstrumentEnabled\""));
    assertFalse(loader.contains("\"maximumInstrumentCount\""));
    assertFalse(loader.contains("\"ticksPerDay\""));
    assertFalse(loader.contains("\"maximumCatchUpTicksPerFrame\""));
    assertFalse(loader.contains("\"executionDifficulty\""));
    assertFalse(loader.contains("loadLiquidityPolicy()"));
    assertFalse(loader.contains("MarketExecutionDifficultyV1"));
    assertFalse(loader.contains("DEFAULT_MAXIMUM_INSTRUMENT_COUNT"));
    assertFalse(loader.contains("optInt"));
    assertTrue(loader.contains("new MarketRuntimeConfigurationV1("));
    String dayOpen =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                + "StarsectorMarketDayOpenSource.java");
    String bootstrap =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/"
                + "StarsectorFreshSessionBootstrap.java");
    assertTrue(dayOpen.contains("LIQUIDITY_BOOTSTRAP_PROJECTION.calculate("));
    assertTrue(dayOpen.contains("selection.liquidityPolicy()"));
    assertTrue(bootstrap.contains("new StarsectorMarketDayOpenSource("));
    assertTrue(bootstrap.contains("observeRawInitialDay("));
    assertFalse(bootstrap.contains("openInitialDay("));
  }

  @Test
  void orderReservationAndFeeSettingsAreFixedInternally() throws IOException {
    String settings = read("mod/sector_bourse/data/config/sector_bourse/settings.json");
    String loader =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "StarsectorOrderSettings.java");
    String bootstrap =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/"
                + "StarsectorFreshSessionBootstrap.java");
    assertFalse(settings.contains("\"priceBufferBps\""));
    assertFalse(settings.contains("\"impactBufferBps\""));
    assertFalse(settings.contains("\"feeBps\""));
    assertFalse(settings.contains("\"minimumFeeCredits\""));
    assertFalse(settings.contains("\"followExecutionDifficulty\""));
    assertTrue(settings.contains("\"maximumActiveOrdersPerAccount\": 20"));
    assertFalse(loader.contains("\"priceBufferBps\""));
    assertFalse(loader.contains("\"impactBufferBps\""));
    assertFalse(loader.contains("\"feeBps\""));
    assertFalse(loader.contains("\"minimumFeeCredits\""));
    assertFalse(loader.contains("\"followExecutionDifficulty\""));
    assertFalse(loader.contains("\"maximumActiveOrdersPerAccount\""));
    assertTrue(loader.contains("StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveOrder"));
    assertTrue(loader.contains("loadCapacityPolicy()"));
    assertTrue(loader.contains("OrderCapacityPolicyV1"));
    assertTrue(loader.contains("OrderReservationPolicyV1"));
    assertFalse(loader.contains("OrderReservationDifficultyPresetV1"));
    assertFalse(loader.contains("MarketExecutionDifficultyV1"));
    assertFalse(loader.contains("new OrderReservationPolicyV1("));
    assertTrue(bootstrap.contains("StarsectorOrderSettings.load()"));
    assertTrue(bootstrap.contains("StarsectorOrderSettings.loadCapacityPolicy()"));
    assertTrue(bootstrap.contains("orderCapacityPolicy.maximumActiveOrdersPerAccount()"));
  }

  @Test
  void riskThresholdsAreFixedInternalAndLegacySettingsAreIgnored() throws IOException {
    String settings = read("mod/sector_bourse/data/config/sector_bourse/settings.json");
    String freshBootstrap =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/"
                + "StarsectorFreshSessionBootstrap.java");
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    assertFalse(settings.contains("\"risk\""));
    assertFalse(
        java.nio.file.Files.exists(
            Paths.get(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                    + "StarsectorRiskSettings.java")));
    assertTrue(freshBootstrap.contains("StockRiskPolicyV1.currentRetailDefault().policyId()"));
    assertTrue(plugin.contains("freshPlan.riskPolicyId()"));
    assertFalse(freshBootstrap.contains("StarsectorRiskSettings"));
    assertFalse(plugin.contains("StarsectorRiskSettings"));
  }

  @Test
  void lunaSettingsSeparateMidCampaignPreferencesFromCampaignStartPolicy() throws IOException {
    String registrar =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "LunaSettingsRegistrar.java");

    assertTrue(registrar.contains("Scope: mid-campaign adjustable. Reopen the terminal"));
    assertTrue(registrar.contains("existing orders and positions"));
    assertTrue(registrar.contains("重开终端生效"));
    assertTrue(registrar.contains("Diagnostics"));
    assertTrue(registrar.contains("诊断"));
    assertFalse(registrar.contains("Current-format saves use their own frozen values"));
    assertFalse(registrar.contains("New campaign only"));
    assertFalse(registrar.contains("仅新开局"));
    assertFalse(registrar.contains("sxb_header_campaign_start"));
    assertFalse(registrar.contains("sxb_text_campaign_start"));
    assertFalse(registrar.contains("sxb_text_internal"));
    assertFalse(registrar.contains("Company names"));
    assertFalse(registrar.contains("公司命名"));
    assertFalse(registrar.contains("sxb_companyNamePlayerCivil"));
    assertFalse(registrar.contains("sxb_companyDisplayNameOverridesZh"));
    assertFalse(registrar.contains("sxb_visibleMarketLimit"));
    assertFalse(registrar.contains("sxb_maximumCatchUpTicksPerFrame"));
    assertFalse(registrar.contains("sxb_initialMarginPercent"));
    assertFalse(registrar.contains("sxb_maintenanceMarginPercent"));
    assertFalse(registrar.contains("sxb_liquidationMarginPercent"));
  }

  @Test
  void campaignStartProfileFreezesPolicyOutsideMutablePlayerPreferences() throws IOException {
    String profile =
        read(
            "src/main/java/org/sectorbourse/contracts/runtime/"
                + "CampaignStartConfigurationV1.java");
    String bootstrap =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/"
                + "StarsectorFreshSessionBootstrap.java");
    String adapter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "StarsectorCampaignStartSettings.java");
    String projection =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/settings/"
                + "StarsectorCampaignStartConfigurationProjectionV1.java");
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    assertTrue(profile.contains("ticksPerDay()"));
    assertTrue(profile.contains("bootstrapSharesOutstandingUnits()"));
    assertTrue(profile.contains("companyProjectionPolicy()"));
    assertTrue(profile.contains("valuationPolicyHash()"));
    assertTrue(profile.contains("configurationHash()"));
    assertTrue(profile.contains("fromRustValidated"));
    assertTrue(profile.contains("canonicalSnapshot()"));
    assertFalse(profile.contains("RuntimeSnapshotDigest"));
    assertFalse(profile.contains("computeHash"));
    assertFalse(profile.contains("MAXIMUM_TICKS_PER_DAY"));
    assertFalse(profile.contains("MAXIMUM_BOARD_LOT_SIZE"));
    assertFalse(profile.contains("maximumMarginLeverage"));
    assertFalse(profile.contains("walletDepositCredits"));
    assertFalse(profile.contains("maximumCatchUpTicksPerFrame"));
    assertFalse(profile.contains("visibleMarketLimit"));
    assertTrue(adapter.contains("StarsectorCampaignStartSettings"));
    assertTrue(adapter.contains("resolveValuationPolicy"));
    assertTrue(adapter.contains("encodeFrozen"));
    assertTrue(adapter.contains("decodeFrozen"));
    assertTrue(adapter.contains("LunaSettingsBridge.load"));
    assertTrue(adapter.contains("projection.freezeCurrent(mergedSettingsJson)"));
    assertFalse(adapter.contains("LiveRuntimeJsonWriteV1"));
    assertFalse(adapter.contains("StrictJson"));
    assertFalse(adapter.contains("EnumSet"));
    assertTrue(projection.contains("LiveOperation.CAMPAIGN_START_CONFIGURATION"));
    assertTrue(projection.contains("OPERATION_FREEZE"));
    assertTrue(projection.contains("OPERATION_ENCODE"));
    assertTrue(projection.contains("OPERATION_DECODE"));
    assertTrue(projection.contains("OPERATION_RESOLVE_VALUATION_POLICY"));
    assertFalse(projection.contains("RuntimeSnapshotDigest"));
    assertTrue(bootstrap.contains("StarsectorCampaignStartSettings.loadCurrent()"));
    assertTrue(bootstrap.contains("campaignStartConfiguration.canonicalSnapshot()"));
    assertTrue(
        bootstrap.contains(
            "campaignStartConfiguration.marketRuntimeConfiguration(selected.instrumentId())"));
    assertTrue(bootstrap.contains("campaignStartConfiguration.ticksPerDay()"));
    assertTrue(plugin.contains("freshPlan.campaignStartConfiguration()"));
    assertTrue(plugin.contains("StarsectorCampaignStartSettings.decodeFrozen("));
    assertTrue(plugin.contains(".campaignStartConfiguration();"));
    assertFalse(plugin.contains("StarsectorCampaignStartSettings.loadCurrent()"));
  }

  @Test
  void packagedPlayerSettingsRetainEveryCurrentSwitchAndReference() throws IOException {
    String packaged = read("mod/sector_bourse/data/config/sector_bourse/settings.json");
    String adapter =
        read("src/starsectorAdapter/resources/data/config/sector_bourse/settings.json");
    assertEquals(adapter, packaged);
    assertTrue(packaged.contains("\"schemaVersion\": 16"));
    assertTrue(packaged.contains("\"extendCreditLimitTo64Bit\": true"));
    assertTrue(packaged.contains("\"abbreviateLargeCreditAmounts\": true"));
    assertTrue(packaged.contains("\"directionColorConvention\": \"chinese\""));
    assertTrue(packaged.contains("\"playerFactionColorPreset\": \"purple\""));
    assertTrue(packaged.contains("\"language\": \"auto\""));
    assertTrue(packaged.contains("\"initialWorkspace\": \"instrument\""));
    assertTrue(packaged.contains("\"showDiagnosticsWorkspace\": true"));
    assertTrue(packaged.contains("\"visibleOrderLimit\": 5"));
    assertTrue(packaged.contains("\"visibleFillLimit\": 5"));
    assertTrue(packaged.contains("\"visibleMarketLimit\": 8"));
    assertTrue(packaged.contains("\"visibleIndustryLimit\": 16"));
    assertTrue(packaged.contains("\"industryNamesPerMarketLimit\": 4"));
    assertTrue(packaged.contains("\"showEconomyPreview\": true"));
    assertTrue(packaged.contains("\"showParticipantAttribution\": true"));
    assertFalse(packaged.contains("\"showAsciiGlitchEffects\""));
    assertTrue(packaged.contains("\"reduceMotion\": false"));
    assertTrue(packaged.contains("\"developerMode\": false"));
    assertTrue(packaged.contains("\"marketDatasetRecordingEnabled\": false"));
    assertTrue(packaged.contains("\"shortSellingEnabled\": true"));
    assertTrue(packaged.contains("\"multiInstrumentEnabled\": true"));
    assertTrue(packaged.contains("\"maximumInstrumentCount\": 100"));
    assertTrue(packaged.contains("\"ticksPerDay\": 1"));
    assertTrue(packaged.contains("\"maximumCatchUpTicksPerFrame\": 4"));
    assertFalse(packaged.contains("\"executionDifficulty\""));
    assertFalse(packaged.contains("\"dailyTurnoverPercent\""));
    assertFalse(packaged.contains("\"playerParticipationPercent\""));
    assertFalse(packaged.contains("\"defaultSpreadPercent\""));
    assertTrue(packaged.contains("\"boardLotSize\": 100"));
    assertTrue(packaged.contains("\"index\""));
    assertTrue(packaged.contains("\"compositeEnabled\": true"));
    assertTrue(packaged.contains("\"industryEnabled\": true"));
    assertTrue(packaged.contains("\"factionReadOnlyEnabled\": true"));
    assertTrue(packaged.contains("\"minimumGroupComponents\": 2"));
    assertTrue(packaged.contains("\"maximumIndustryIndices\": 12"));
    assertTrue(packaged.contains("\"maximumFactionIndices\": 8"));
    assertTrue(packaged.contains("\"contracts\""));
    assertTrue(packaged.contains("\"commodityContractsEnabled\": true"));
    assertTrue(packaged.contains("\"commodityContractCycleGameDays\": 30"));
    assertTrue(packaged.contains("\"commodityContractSettlementWindowGameDays\": 2"));
    assertTrue(packaged.contains("\"commodityContractMultiplierUnits\": 100"));
    assertTrue(packaged.contains("\"company\""));
    assertTrue(packaged.contains("\"includePlayerOwned\": true"));
    assertTrue(packaged.contains("\"includeNonFunctional\": false"));
    assertTrue(packaged.contains("\"includeBuilding\": false"));
    assertTrue(packaged.contains("\"includeUpgrading\": false"));
    assertTrue(packaged.contains("\"bootstrapSharesOutstandingBillions\": 0.01"));
    assertTrue(packaged.contains("\"bootstrapMinimumMarketCapBillions\": 6.3"));
    assertTrue(packaged.contains("\"bootstrapMaximumMarketCapBillions\": 1000000.0"));
    assertTrue(packaged.contains("\"bootstrapFallbackPriceCredits\": 1000.0"));
    assertTrue(packaged.contains("\"companyNames\""));
    assertTrue(packaged.contains("\"playerCivil\": \"\""));
    assertTrue(packaged.contains("\"playerResources\": \"\""));
    assertTrue(packaged.contains("\"playerIndustry\": \"\""));
    assertTrue(packaged.contains("\"playerMedicalResearch\": \"\""));
    assertTrue(packaged.contains("\"playerFrontier\": \"\""));
    assertTrue(packaged.contains("\"walletDepositCredits\": 1000"));
    assertTrue(packaged.contains("\"walletWithdrawalCredits\": 1000"));
    assertTrue(packaged.contains("\"primaryOrderQuantity\": 100"));
    assertTrue(packaged.contains("\"secondaryOrderQuantity\": 1000"));
    assertTrue(packaged.contains("\"defaultTimeInForce\": \"GTC\""));
    assertTrue(packaged.contains("\"stopLossPercent\": 5.0"));
    assertTrue(packaged.contains("\"stopProtectionPercent\": 5.0"));
    assertFalse(packaged.contains("\"priceBufferBps\""));
    assertFalse(packaged.contains("\"impactBufferBps\""));
    assertFalse(packaged.contains("\"feeBps\""));
    assertFalse(packaged.contains("\"minimumFeeCredits\""));
    assertFalse(packaged.contains("\"followExecutionDifficulty\""));
    assertTrue(packaged.contains("\"maximumActiveOrdersPerAccount\": 20"));
    assertFalse(packaged.contains("\"risk\""));
  }

  @Test
  void workstationTextBudgetsNeverUseInflatedMinimumWidths() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");

    assertTrue(dialog.contains("WorkstationTextBudgetV1.availableWidth"));
    assertFalse(dialog.matches("(?s).*Math\\.max\\((?:120|220|240|260)f,\\s*width\\s*-.*"));
    // 预览按钮文字只能由生产 retained Button 测量；旧手绘按钮已删除。
    assertFalse(preview.contains("drawButton("));
    assertFalse(preview.contains("buttonText("));
    assertTrue(preview.contains("new TradingWorkstationHeaderViewV1("));
  }

  @Test
  void companyWorkspaceKeepsClassificationEvidenceOutOfPlayerCopy() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String en = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String zh = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertFalse(dialog.contains("sxb.ui.company.classification_hash"));
    assertFalse(en.contains("\"sxb.ui.company.classification_hash\""));
    assertFalse(zh.contains("\"sxb.ui.company.classification_hash\""));
  }

  @Test
  void marketFactionCycleIncludesAReusableGroupedView() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewRail = read("tools/ui_preview/org/sectorbourse/preview/PreviewMarketRailV1.java");
    String marketRailFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "MarketRailFixtureContentV1.java");

    assertTrue(dialog.contains("boolean marketGroupByFaction"));
    assertTrue(dialog.contains("marketGroupByFaction = !marketGroupByFaction"));
    assertTrue(dialog.contains("request.groupByFaction = marketGroupByFaction"));
    assertTrue(dialog.contains("marketFactionGroupMarker"));
    assertTrue(dialog.contains("sxb.ui.market.filter.faction"));
    assertTrue(preview.contains("\"grouped\".equalsIgnoreCase(args[4])"));
    assertTrue(preview.contains("PreviewMarketRailV1.draw("));
    assertTrue(previewRail.contains("MarketRailFixtureContentV1.create("));
    assertTrue(marketRailFixture.contains("FACTIONS"));
    assertTrue(marketRailFixture.contains("grouped"));
  }

  @Test
  void canonicalWorkstationKeepsOneInspectorRailWithoutResolutionBreakpoints() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");

    assertFalse(dialog.contains("INSPECTOR_DRAWER_BREAKPOINT"));
    assertTrue(dialog.contains("OPTION_TOGGLE_INSPECTOR"));
    assertTrue(dialog.contains("shouldShowInspector()"));
    assertTrue(dialog.contains("workstationInspectorOpen = !workstationInspectorOpen"));
    assertTrue(dialog.contains("TradingWorkstationSurfaceV1.TICKET"));
    assertTrue(dialog.contains("openCompactInspector()"));
    assertTrue(dialog.contains("workstationShowInspector"));
    assertTrue(preview.contains("\"drawer-closed\".equalsIgnoreCase(args[4])"));
    assertTrue(preview.contains("proportional-logical-layout target="));
    assertTrue(preview.contains("TradingWorkstationLayoutV1.resolve("));
    assertTrue(preview.contains("if (inspectorVisible && inspectorBounds != null)"));
  }

  @Test
  void obsoleteEntryTitleAnimationIsRemovedWithoutResidualInputBlocking() throws IOException {
    String layout =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationLayoutV1.java");
    String input =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationInputV1.java");
    String paint =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationPaintV1.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    assertFalse(layout.contains("EntryTitle"));
    assertFalse(layout.contains("renderEntryTitleOverlay"));
    assertFalse(input.contains("EntryTitle"));
    assertFalse(input.contains("entryTitleMotionActive"));
    assertFalse(paint.contains("EntryTitle"));
    assertFalse(preview.contains("EntryTitle"));
    assertFalse(preview.contains("sxb.preview.entryMillis"));
    assertTrue(
        Files.notExists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                    + "EntryTitleCrossfadeV1.java")));
    assertTrue(
        Files.notExists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                    + "EntryTitleOverlayV1.java")));
  }

  @Test
  void sharedButtonsUseFlatArmorHierarchyWithoutRoundedBranches() throws IOException {
    String button =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "Button.java");
    String tabs =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "Tabs.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String glassPaint =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "UiRoundedGlassPaintV1.java");

    assertTrue(button.contains("SPACECRAFT"));
    assertFalse(button.contains("ROUNDED"));
    assertTrue(button.contains("paintSpacecraftSurface(context, theme);"));
    assertTrue(button.contains("UiRoundedGlassPaintV1.fillArmorControl("));
    assertTrue(button.contains("selectionSurfaceSuppressed()"));
    assertTrue(button.contains("colors.surfaceAlternate()"));
    assertTrue(button.contains("selectedSurfaceFill(theme)"));
    assertTrue(button.contains("paintCalendarSurface(context, theme);"));
    assertTrue(button.contains("UiRoundedGlassPaintV1.fillArmor(context, surface, fill"));
    assertTrue(button.contains("mixRgb(fill, 0xffffffff, 0.10f)"));
    assertTrue(button.contains("color = theme.colors().inkFor(textSurface);"));
    assertTrue(button.contains("color = theme.colors().readableText(color, textSurface);"));
    assertTrue(button.contains("return accentButtonFill(theme, hovered);"));
    assertTrue(button.contains("return neutralButtonFill(theme, hovered);"));
    assertFalse(button.contains("paintGlassSheen"));
    assertFalse(button.contains("UiRoundedGlassPaintV1.fill(context"));
    assertFalse(button.contains("UiRoundedGlassPaintV1.outline(context"));
    assertTrue(tabs.contains("selectedFillColor(theme),"));
    assertTrue(tabs.contains("0.96f"));
    assertTrue(tabs.contains("return colors.primaryAction();"));
    assertTrue(
        tabs.contains(
            "theme.colors().readableText(theme.colors().inkFor(selectedFill), selectedFill)"));
    assertTrue(tabs.contains("unselectedTextArgb"));
    assertFalse(tabs.contains("paintGlassSheen"));
    // 预览不再手绘按钮背景和文字；所有按钮由生产 retained Button 执行。
    assertFalse(preview.contains("drawButton("));
    assertFalse(preview.contains("buttonRoundedShape("));
    assertFalse(preview.contains("mixColor(PANEL_ALT, color, toneMix"));
    assertFalse(button.contains("UiChamferPaintV1"));
    assertTrue(glassPaint.contains("MIN_OUTLINE_WIDTH = 1.5f"));
    assertTrue(glassPaint.contains("fillArmorLayered("));
    assertTrue(glassPaint.contains("fillArmorWithRoundedHole("));
    assertTrue(glassPaint.contains("fillArmorWithRectHoles("));
  }

  @Test
  void sharedThemeUsesLightFlatTradingTerminalTokens() throws IOException {
    String palette = read("src/main/java/org/sectorbourse/ui/TradingWorkstationPaletteV1.java");
    assertTrue(palette.contains("BACKGROUND = 0xffeef4f9"));
    assertTrue(palette.contains("HEADER = 0xffffffff"));
    assertTrue(palette.contains("NAV = 0xfff5f9fd"));
    assertTrue(palette.contains("PANEL = 0xffffffff"));
    assertTrue(palette.contains("PANEL_ALTERNATE = 0xffedf4fa"));
    assertTrue(palette.contains("CHART = 0xffffffff"));
    assertTrue(palette.contains("TEXT = ensureOnSurfaces(chooseInk(PANEL)"));
    assertTrue(palette.contains("MUTED_TEXT = ensureOnSurfaces("));
    assertTrue(palette.contains("STAR_UI_BUTTON_BG_DARK = 0xff1f5e70"));
    assertTrue(palette.contains("STAR_UI_BUTTON_INSET = 0xff57cafa"));
    assertTrue(palette.contains("STAR_UI_WIDGET_BORDER = 0xff64c8ff"));
    assertTrue(palette.contains("ACCENT = ensureOnSurfaces(STAR_UI_BUTTON_BG_DARK"));
    assertTrue(palette.contains("STAR_UI_BUTTON_BG_DARK"));
    // 方向色只画文字、细边和短轨；这里锁定在白底/浅装甲面上仍达 4.5:1 的实色。
    assertTrue(palette.contains("POSITIVE = ensureOnSurfaces(0xff146b46"));
    assertTrue(palette.contains("NEGATIVE = ensureOnSurfaces(0xffa63735"));
    assertTrue(palette.contains("CATEGORY_SECONDARY = 0xffc6d2ef"));
    assertTrue(palette.contains("CATEGORY_TERTIARY = 0xff0f7f83"));
    assertFalse(palette.contains("0xff140726"));
    assertFalse(palette.contains("0xff091222"));
    String glass =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "UiRoundedGlassPaintV1.java");
    // 悬停强调必须走 2–3px 透明内孔实心环，不能再恢复三段短高光条或把细线当装甲。
    assertTrue(glass.contains("static void highlightArmorRim("));
    assertFalse(glass.contains("paintGlassAccents("));
    assertFalse(glass.contains("paintGlassSheen("));
    assertFalse(glass.contains("paintPrismFlow"));
    assertFalse(glass.contains("PRISM_PERIOD_NANOS"));
    assertFalse(glass.contains("fillRoundedGradient"));
  }

  @Test
  void playerFacingChartCopyOmitsViewportAndModelActivityDiagnostics() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String copy = methodBody(dialog, "private PriceChartContentV1.CopyV1 priceChartCopy(");
    assertTrue(copy.contains("ohlcHeaderParts("));
    assertTrue(copy.contains("readoutParts("));
    assertTrue(copy.contains("indicatorLegendParts("));
    assertTrue(copy.contains("volumeLegend("));
    assertFalse(copy.contains("模型活动量"));
    assertFalse(copy.contains("sxb.ui.chart.viewport"));
    assertFalse(copy.contains("sxb.ui.chart.cursor"));
    assertFalse(dialog.contains("private String chartActivityReadoutText("));
    assertFalse(dialog.contains("sxb.ui.chart.activity.model"));
    String chartFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "PriceChartFixtureContentV1.java");
    String preview = read("tools/ui_preview/org/sectorbourse/preview/PreviewPriceChartV1.java");
    assertTrue(chartFixture.contains("ohlcHeaderParts("));
    assertTrue(chartFixture.contains("indicatorLegendParts("));
    assertTrue(chartFixture.contains("volumeLegend("));
    assertFalse(chartFixture.contains("视口"));
    assertFalse(chartFixture.contains("模型活动量"));
    assertFalse(chartFixture.contains("游标 "));
    assertFalse(preview.contains("PriceChartContentV1.CopyV1"));
    assertTrue(preview.contains("PriceChartFixtureContentV1.create("));
  }

  @Test
  void portholeObservationWindowUsesMeasuredRemainingSpaceInPreviewAndRuntime() throws IOException {
    String geometry = read("src/main/java/org/sectorbourse/ui/TradingWorkstationPortholeV1.java");
    assertTrue(geometry.contains("MIN_VISIBLE_HEIGHT = 84f"));
    assertTrue(geometry.contains("OPENING_RADIUS = 64f"));
    assertTrue(geometry.contains("FRAME_BAND = 6f"));
    assertFalse(geometry.contains("GLASS_TINT"));
    assertFalse(geometry.contains("GLASS_REFLECTION"));
    assertFalse(geometry.contains("writeGlassReflectionGlints"));
    assertTrue(geometry.contains("BREATH_PERIOD_NANOS = 7_200_000_000L"));
    assertTrue(geometry.contains("remainingInViewport("));
    assertTrue(geometry.contains("CONTENT_GAP"));
    assertTrue(geometry.contains("BOTTOM_MARGIN"));
    assertFalse(geometry.contains("MAX_INLINE_WIDTH"));
    assertFalse(geometry.contains("MAX_INLINE_HEIGHT"));
    String readOnly =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "ReadOnlyDataViewV1.java");
    assertTrue(readOnly.contains("public UiRect portholeBounds()"));
    assertTrue(readOnly.contains("scrollView.contentHeight()"));
    assertTrue(readOnly.contains("TradingWorkstationPortholeV1.remainingInViewport("));
    String company =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyResearchViewV1.java");
    assertTrue(company.contains("public UiRect portholeBounds()"));
    assertTrue(company.contains("scrollView.contentHeight()"));
    String previewReadOnly =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewReadOnlyDataV1.java");
    assertTrue(previewReadOnly.contains("paintPorthole("));
    assertTrue(previewReadOnly.contains("view.portholeBounds()"));
    assertTrue(previewReadOnly.contains("PreviewPortholeEnvironmentV1.paintPassThrough("));
    String previewPorthole =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewPortholeEnvironmentV1.java");
    assertTrue(previewPorthole.contains("AlphaComposite.Clear"));
    assertTrue(previewPorthole.contains("TradingWorkstationPortholeV1.FRAME_BAND"));
    assertTrue(previewPorthole.contains("TradingWorkstationPortholeV1.openingRadius("));
    assertTrue(previewPorthole.contains("paintObservationAids("));
    assertTrue(previewPorthole.contains("settings.reinforcedFrame()"));
    assertFalse(previewPorthole.contains("writeGlassReflectionGlints("));
    assertFalse(previewPorthole.contains("glassTint"));
    String runtimePortholePaint =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationPaintV1.java");
    assertTrue(runtimePortholePaint.contains("drawPortholeObservationAids("));
    assertTrue(runtimePortholePaint.contains("frameGlowMultiplier()"));
    assertTrue(runtimePortholePaint.contains("reinforcedFrame()"));
    assertFalse(runtimePortholePaint.contains("writeGlassReflectionGlints("));
    assertFalse(runtimePortholePaint.contains("glassTint"));
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    assertTrue(preview.contains("PreviewReadOnlyDataV1.paintPorthole("));
    assertTrue(preview.contains("companyGraphics, view.portholeBounds(), animationTimeNanos"));
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    assertTrue(dialog.contains("new ReadOnlyDataViewV1("));
    assertTrue(dialog.contains("chainSurfaceHint"));
    assertTrue(dialog.contains("workspace == WorkspaceId.PORTHOLE"));
    assertTrue(dialog.contains("workspace == WorkspaceId.ORDERS"));
    assertTrue(dialog.contains("activeWorkstationPorthole()"));
    assertTrue(dialog.contains("setWorkstationPorthole("));
    assertTrue(dialog.contains("drawRoundedLocalWithHole("));
    assertTrue(dialog.contains("drawWorkstationPortholeFrame("));
    assertTrue(dialog.contains("TradingWorkstationPortholeV1.openingRadius("));
    assertTrue(dialog.contains("drawWorkstationChassis("));
    assertTrue(dialog.contains("GL11.glScissor("));
    assertTrue(dialog.contains("System.nanoTime()"));
    assertTrue(dialog.contains("frameGlowMultiplier()"));
    assertTrue(dialog.contains("drawPortholeObservationAids("));
    assertTrue(dialog.contains("setWorkstationPortholes("));
    assertTrue(dialog.contains("readOnlyDataView.portholeBoundsList()"));
    assertTrue(dialog.contains("companyResearchView.portholeBounds()"));
    assertTrue(
        dialog.contains(
            "setWorkstationPorthole(WorkspaceId.MARKETS, marketScreenerView.portholeBounds())"));
    String previewMarket =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewMarketScreenerV1.java");
    assertTrue(previewMarket.contains("view.portholeBounds()"));
    assertTrue(previewMarket.contains("PreviewReadOnlyDataV1.paintPorthole("));
    String market =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "MarketScreenerViewV1.java");
    assertTrue(
        market.contains("TradingWorkstationPortholeV1.remainingBeside("),
        "industry heatmap porthole must come from the square's measured right edge");
    String rail =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyRailViewV1.java");
    assertTrue(rail.contains("public UiRect portholeBounds()"));
    String ticket =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingTicketViewV1.java");
    assertTrue(ticket.contains("public UiRect portholeBounds()"));
    String panel =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingPanelViewV1.java");
    assertTrue(panel.contains("public UiRect portholeBounds()"));
    assertTrue(dialog.contains("activeWorkstationInspectorPorthole()"));
    assertTrue(dialog.contains("activeWorkstationRailPorthole()"));
    assertTrue(dialog.contains("setWorkstationInspectorPorthole("));
    assertTrue(dialog.contains("setWorkstationRailPorthole("));
    assertTrue(dialog.contains("companyRailView.portholeBounds()"));
    String previewControls =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewTradingControlsV1.java");
    assertTrue(previewControls.contains(".portholeBounds()"));
    String previewSide =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewSecondarySidePanelsV1.java");
    assertTrue(previewSide.contains(".portholeBounds()"));
    String previewRail =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewCompanyRailV1.java");
    assertTrue(previewRail.contains(".portholeBounds()"));
  }

  @Test
  void accountCalendarUsesDailyTotalAssetChangeAndAutoFollowingCompactMonth() throws IOException {
    String snapshot = read("rust/crates/sxb-abi/src/live_runtime_account_snapshot.rs");
    assertTrue(snapshot.contains("daily_asset_history_view("));
    assertTrue(snapshot.contains("external_flow"));
    assertTrue(snapshot.contains("official_close_history()"));
    String mapping =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "LiveRuntimeDomainTypedMappingV1.java");
    assertFalse(mapping.contains("account daily history net does not match its components"));
    String presenter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationPresenterV1.java");
    String compact = methodBody(presenter, "AccountInspectorContentV1 accountInspectorContent(");
    assertTrue(compact.contains("compactWindow.monthStartDay()"));
    assertFalse(compact.contains("session().accountCalendarMonth"));
  }

  @Test
  void directionColorsAndHighDpiRenderingShareActiveConfiguration() throws IOException {
    String theme =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "UiTheme.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String renderContext =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/render/"
                + "StarsectorUiRenderContext.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");

    assertTrue(theme.contains("activateDirectionConvention("));
    assertTrue(theme.contains("createChineseDirectionTheme("));
    assertTrue(dialog.contains("applyDirectionColorConvention("));
    assertTrue(dialog.contains("UiTheme.activateDirectionConvention("));
    assertTrue(dialog.contains("runtimeLineWidth("));
    assertTrue(renderContext.contains("scaledLineWidth("));
    assertTrue(renderContext.contains("GL11.GL_LINE_SMOOTH"));
    assertTrue(preview.contains("sxb.preview.directionColorConvention"));
    assertTrue(preview.contains("MASTER_SUPERSAMPLE = 2"));
    assertTrue(preview.contains("KEY_FRACTIONALMETRICS"));
    assertTrue(preview.contains("downsampleMaster("));
  }

  @Test
  void tradingFormsLockLabelColumnsAndStepControlsToFourPixelGrid() throws IOException {
    String metrics = read("src/main/java/org/sectorbourse/ui/TradingWorkstationMetricsV1.java");
    String content =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingFormContentV1.java");
    String view =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingFormViewV1.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String controls =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewTradingControlsV1.java");
    String tradingFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingFormFixtureContentV1.java");

    assertTrue(metrics.contains("GRID = 4"));
    assertTrue(metrics.contains("CONTROL_HEIGHT = 28"));
    assertTrue(metrics.contains("FORM_LABEL_WIDTH = 48"));
    assertTrue(metrics.contains("STEP_BUTTON_WIDTH = 28"));
    assertTrue(content.contains("withFixedWidth"));
    assertTrue(view.contains("cell.fixedWidth() > 0"));
    assertTrue(controls.contains("TradingFormFixtureContentV1.ticket("));
    assertTrue(
        tradingFixture.contains(".withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH)"));
    assertTrue(
        tradingFixture.contains(".withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)"));
    assertTrue(dialog.contains(".withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH)"));
    assertTrue(dialog.contains(".withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)"));
  }

  @Test
  void marketWorkspaceUsesSharedRetainedListAndHeatmapWithPlayerCopy() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewMarket =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewMarketScreenerV1.java");
    String marketFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "MarketScreenerFixtureContentV1.java");
    String content =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "MarketScreenerContentV1.java");
    String view =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "MarketScreenerViewV1.java");
    String heatmap =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "SectorHeatmapV1.java");
    String ranking =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "MarketRankingOverlayPanelV1.java");
    String sessionInput =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalSessionInputV1.java");
    String sessionState =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalSessionStateV1.java");

    assertTrue(dialog.contains("buildMarketScreenerView("));
    assertTrue(dialog.contains("new MarketScreenerViewV1("));
    assertTrue(dialog.contains("marketSectorAggregates("));
    assertTrue(dialog.contains("buildMarketInspectorView("));
    assertTrue(dialog.contains("OPTION_MARKET_SCREENER_SELECT_PREFIX"));
    assertTrue(dialog.contains("OPTION_MARKET_SCREENER_SECTOR_PREFIX"));
    assertTrue(dialog.contains("marketScreenerFilteredIds(snapshot, universe)"));
    assertTrue(dialog.contains("screenerTone(projected.tone)"));
    assertTrue(dialog.contains("marketSectorDisplayName("));
    assertTrue(dialog.contains("session.assetFilter = AssetFilter.STOCKS;"));
    assertTrue(content.contains("enum ViewV1"));
    assertTrue(view.contains("SectorHeatmapV1"));
    assertTrue(heatmap.contains("tileBounds"));
    assertTrue(
        heatmap.contains("void translateTree(float deltaX, float deltaY)"),
        "scrolling must translate cached treemap rectangles with the retained child");
    assertTrue(
        sessionState.contains("marketScreenerMode = MarketScreenerContentV1.ViewV1.HEATMAP"),
        "new market sessions must open on the heatmap");
    assertTrue(sessionInput.contains("marketHeatmapScope = MarketHeatmapScope.COMPANY;"));
    assertTrue(sessionInput.contains("ui().openMarketIndustryFilterPopover();"));
    assertTrue(sessionInput.contains("ui().openMarketRankingOverlay();"));
    assertTrue(ranking.contains("new ScrollView("));
    assertTrue(ranking.contains("MarketScreenerViewV1.createTable("));
    assertTrue(preview.contains("PreviewMarketScreenerV1.drawMain("));
    assertTrue(preview.contains("PreviewMarketScreenerV1.inspectorContent()"));
    assertTrue(previewMarket.contains("new MarketScreenerViewV1("));
    assertTrue(previewMarket.contains("MarketScreenerFixtureContentV1.create("));
    assertFalse(previewMarket.contains("MarketScreenerContentV1.builder("));
    assertTrue(marketFixture.contains("\"market-enter-trade\""));
    assertTrue(marketFixture.contains("\"market-open-ranking\""));
    assertFalse(dialog.contains("renderWorkstationMarketSummary"));
    assertFalse(dialog.contains("addMarketMoverButton"));
    assertFalse(preview.contains("drawMarketsMain"));
    assertFalse(marketFixture.contains("\"ACTIVE\""));
    assertFalse(marketFixture.contains("\"PENDING\""));
    assertFalse(marketFixture.contains("\"MKT\""));
    assertFalse(marketFixture.contains("\"BUY\""));
    assertFalse(marketFixture.contains("\"SELL\""));
  }

  @Test
  void marketWorkspaceOmitsOverviewAndInspectorInRuntimeAndPreview() throws IOException {
    String layout =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationLayoutV1.java");
    String input =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationInputV1.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");

    assertTrue(layout.contains("boolean shouldShowQuoteStrip()"));
    assertTrue(layout.contains("session().navigation.current() != WorkspaceId.MARKETS"));
    assertTrue(input.contains("shouldShowQuoteStrip()"));
    assertTrue(preview.contains("shellWorkspace != Workspace.MARKETS"));
    assertTrue(preview.contains("quoteStripVisible"));
  }

  @Test
  void accountActivityUsesIndependentSegmentedTabs() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewData =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewReadOnlyDataV1.java");
    String accountFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "AccountFixtureContentV1.java");

    assertTrue(dialog.contains("OPTION_ACCOUNT_ACTIVITY_PREFIX"));
    assertTrue(dialog.contains("TradingTerminalSessionController.OPTION_ACCOUNT_ACTIVITY_PREFIX"));
    assertTrue(dialog.contains("ACCOUNT_ACTIVITY_TABS.routeId("));
    assertTrue(dialog.contains("AccountActivityModeV1.fromId("));
    assertFalse(dialog.contains("accountActivityMode.next()"));
    assertTrue(dialog.contains("OPTION_ACCOUNT_ACTIVITY_PREVIOUS"));
    assertTrue(dialog.contains("OPTION_ACCOUNT_ACTIVITY_NEXT"));
    assertTrue(dialog.contains("TradingListWindowV1.page("));
    assertTrue(dialog.contains("accountActivityPage"));
    assertTrue(dialog.contains("accountActivityContent("));
    assertTrue(dialog.contains("new ReadOnlyDataContentV1.PagerV1("));
    assertFalse(preview.contains("PreviewReadOnlyDataV1.secondaryTrayContent("));
    assertTrue(dialog.contains("blocks.addAll(activity.blocks())"));
    // 预览只委托生产账户夹具与生产 View，不再复制页签和分页数据。
    assertTrue(previewData.contains("AccountFixtureContentV1.dashboard("));
    assertFalse(previewData.contains("new ReadOnlyDataContentV1.PagerV1("));
    assertTrue(accountFixture.contains("\"风险事件\""));
    assertTrue(accountFixture.contains("账本流水"));
  }

  @Test
  void accountPositionTablesUseSharedRetainedPixelColumns() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    assertTrue(dialog.contains("accountPositionColumns("));
    assertTrue(dialog.contains("accountPositionRows("));
    assertTrue(dialog.contains("readOnlyTable("));
    assertEquals(0, countOccurrences(dialog, "renderAccountPositionTable(ui"));
    assertFalse(dialog.contains("accountPositionLine("));
    assertFalse(dialog.contains("padTableCell("));
    assertFalse(dialog.contains("AccountPositionTableRendererV1"));
    assertFalse(dialog.contains("WeightedTableRendererV1"));
    assertFalse(dialog.contains("%-18s %8d  %10s"));
    assertFalse(dialog.contains("%-14s %10d %12s %14s %14s %14s"));
  }

  @Test
  void orderRowsUseSharedSelectableTableWithoutSelectButtons() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String method = methodBody(dialog, "private ReadOnlyDataContentV1 ordersPageContent(");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    assertTrue(method.contains("ReadOnlyDataContentV1.cards("));
    assertTrue(method.contains("@order-row-select"));
    assertTrue(method.contains("selectedOrderId"));
    assertTrue(method.contains("order.orderId()"));
    assertTrue(method.contains("OPTION_SELECT_ORDER_PREFIX"));
    assertFalse(method.contains("> SELECT"));
    String previewOrders =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "OrdersFixtureContentV1.java");
    assertTrue(preview.contains("OrdersFixtureContentV1.dashboard("));
    assertTrue(previewOrders.contains("new OrdersDashboardContentV1.OrderCardV1("));
    assertTrue(previewOrders.contains("preview-order-"));
    assertFalse(preview.contains("PreviewReadOnlyDataV1.ordersContent("));
  }

  @Test
  void workstationRefreshFingerprintIncludesLocalPageAndFilterState() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String fingerprint = methodBody(dialog, "private String workstationDataFingerprint()");

    assertTrue(fingerprint.contains("companyStatusFilter.name()"));
    assertTrue(fingerprint.contains("terminalOrderHistory"));
    assertTrue(fingerprint.contains("accountActivityPage"));
    assertTrue(fingerprint.contains("companyListScrollRow"));
    assertTrue(fingerprint.contains("marketScrollRow"));
    assertTrue(fingerprint.contains("marketScreenerMode.name()"));
    assertTrue(fingerprint.contains("marketScreenerPage"));
    assertTrue(fingerprint.contains("marketSectorFilter"));
    assertTrue(fingerprint.contains("companyResearchSection.name()"));
    assertTrue(fingerprint.contains("companyNewsPage"));
    assertTrue(fingerprint.contains("ticketAutoBatch"));
    assertTrue(fingerprint.contains("ticketCloseMode"));
    assertTrue(fingerprint.contains("ticketMarginLeverage.halfUnits()"));
    assertTrue(fingerprint.contains("positionClosePercentageDraft"));
  }

  @Test
  void globalHeaderDoesNotExposeInternalPersistenceStatusCodes() throws IOException {
    String presenter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalSessionPresenterV1.java");
    String tradingLine = methodBody(presenter, "String workstationTradingLine()");
    String stateCopy = methodBody(presenter, "String persistenceStateText(");

    assertFalse(tradingLine.contains("persistenceStateText("));
    assertFalse(tradingLine.contains("statusCode()"));
    assertTrue(stateCopy.contains("status.writeAllowed()"));
    assertTrue(stateCopy.contains("sxb.ui.status.writable"));
    assertTrue(stateCopy.contains("sxb.ui.status.read_only"));
  }

  @Test
  void hoverAccentGeometryUsesSharedRetainedSegmentsWithoutLegacyChrome() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String drawHover = methodBody(dialog, "private void drawWorkstationHoverAccents(");

    assertTrue(dialog.contains("updateHoveredWorkstationRegion()"));
    assertTrue(drawHover.contains("workstationRegionBounds("));
    assertTrue(dialog.contains("drawHoveredPanelAccents("));
    assertFalse(dialog.contains("workstationChromeSegments"));
    assertFalse(dialog.contains("TradingWorkstationChromeV1.decorativeSegments("));
    assertFalse(dialog.contains("TradingWorkstationChromeV1.asciiMicroNodes("));
    assertFalse(dialog.contains("AsciiGlitchPatternV1"));
  }

  @Test
  void listRowsUseSelectionChromeInsteadOfActionButtonOutlines() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String rowButton = methodBody(dialog, "private ButtonAPI addWorkstationListRowButtonAt(");

    assertTrue(rowButton.contains("TRANSPARENT_CONTROL"));
    assertTrue(rowButton.contains("region.addListRowChrome("));
    assertFalse(rowButton.contains("region.addButtonChrome("));
    assertTrue(dialog.contains("renderListRowBackgrounds("));
    assertTrue(dialog.contains("fillListRow("));
    assertTrue(dialog.contains("ListRowChromeV1"));
    assertTrue(dialog.contains("addWorkstationListRowButtonAt("));
    assertTrue(dialog.contains("CompanyRailViewV1.rowCapacity("));
    assertTrue(dialog.contains("companySelectionStatusTone("));
  }

  @Test
  void quoteBusinessTitleUsesClassifiedIndustryAndRealIndustryCommodities() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");

    assertTrue(dialog.contains("instrumentBusinessTitle(instrumentId)"));
    assertTrue(dialog.contains("request.hasDisplayCompanySupply = true"));
    assertTrue(dialog.contains("request.displayCompanySectorId"));
    assertTrue(dialog.contains("request.displayCompanyMarkets"));
    assertTrue(dialog.contains("request.displayCompanyClassifications"));
    assertTrue(dialog.contains("projected.displayCompanySupplyLabels"));
    assertFalse(dialog.contains("commodity.illegal() || !commodity.supplyLegal()"));
    assertFalse(dialog.contains("saturatedAdd("));
    assertTrue(dialog.contains("name + \" - \" + sector"));
    assertFalse(dialog.contains("综合商品、服务"));
  }

  @Test
  void companyResearchDisclosesCommittedIndustrySupplyGoods() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String companyFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyResearchFixtureContentV1.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");
    String overview =
        methodBody(dialog, "CompanyResearchContentV1 companyOverviewDashboardContent(");
    String coverage =
        methodBody(
            dialog, "private CompanyResearchContentV1.CoveragePanelV1 companyCoveragePanel(");
    String operations =
        methodBody(dialog, "private CompanyResearchContentV1 companyOperationsDashboardContent(");
    String catalog =
        methodBody(dialog, "private CompanyResearchContentV1 catalogCompanyEmptyBreakdown(");
    String supply = methodBody(dialog, "private String companyIndustrySupplyText(");
    String summary = methodBody(dialog, "private String classifiedCommoditySummary(");

    assertTrue(overview.contains("companyCoveragePanel("));
    assertTrue(coverage.contains("companyIndustrySupplyText(state, instrumentId, 4)"));
    assertTrue(operations.contains("companyIndustrySupplyText(state, instrumentId, 4)"));
    assertTrue(catalog.contains("sxb.ui.company.catalog_unavailable"));
    assertTrue(supply.contains("sxb.ui.company.supply_unavailable"));
    assertTrue(supply.contains("sxb.ui.company.supply_none"));
    assertTrue(supply.contains("sxb.ui.company.supply_commodities"));
    assertTrue(summary.contains("hasDisplayCompanySupply = true"));
    assertTrue(summary.contains("displayCompanyMarkets"));
    assertTrue(summary.contains("displayCompanyClassifications"));
    assertTrue(summary.contains("displayCompanySupplyLabels"));
    assertTrue(summary.contains("displayCompanySupplyOmittedCount"));
    assertFalse(summary.contains("commodity.illegal() || !commodity.supplyLegal()"));
    assertFalse(summary.contains("Collections.sort("));
    assertFalse(summary.contains("saturatedAdd("));
    assertTrue(summary.contains("sxb.ui.company.supply_more"));
    assertTrue(preview.contains("CompanyResearchFixtureContentV1.content("));
    assertTrue(companyFixture.contains("\"行业与主要供给商品\""));
    assertTrue(companyFixture.contains("铁矿石、精炼金属、重型机械"));
    String[] keys = {
      "sxb.ui.company.industry_supply",
      "sxb.ui.company.supply_commodities",
      "sxb.ui.company.supply_more",
      "sxb.ui.company.supply_unavailable",
      "sxb.ui.company.supply_none",
      "sxb.ui.company.supply_catalog_unavailable"
    };
    for (String key : keys) {
      assertTrue(english.contains("\"" + key + "\""));
      assertTrue(chinese.contains("\"" + key + "\""));
    }
  }

  @Test
  void autoBatchCannotBeSubmittedTwiceAndCanBeCancelledFromTheTicket() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");

    assertTrue(dialog.contains("activeAutoBatchCount"));
    assertTrue(dialog.contains("activeAutoBatchOrderIds"));
    assertFalse(dialog.contains("activeAutoBatchOrders("));
    assertTrue(dialog.contains("rejectDuplicateAutoBatch("));
    assertTrue(dialog.contains("OPTION_TICKET_CANCEL_AUTO_BATCH"));
    assertTrue(dialog.contains("cancelAutoBatchOrdersForSelectedInstrument()"));
    assertTrue(dialog.contains("ticketSubmitText(true)"));
    assertTrue(dialog.contains("ticketSubmitText(false)"));
    assertTrue(dialog.contains("activeBatchCount == 0"));
    assertTrue(dialog.contains("先撤销再加单"));
    assertTrue(dialog.contains("maximumAffordableCashBuyQuantity("));
    assertTrue(dialog.contains("ticketMarginPreviewBoundedMaxBuyUnits"));
    assertFalse(dialog.contains("boundedMaximumBuyQuantity("));
    assertTrue(dialog.contains("ticketFinancing == TicketFinancing.MARGIN_LONG"));
    assertFalse(dialog.contains("ticketMarginPreview.maxBuyQuantity().units()"));
    assertTrue(dialog.contains("clampTicketQuantityToAffordable("));
    assertTrue(dialog.contains("OrderTicketQuantityProjectionV1.EstimateV1"));
    assertTrue(dialog.contains("ticketCashReservationShortfallMinorUnits"));
    assertFalse(dialog.contains("CashBuyReservationEstimatorV1"));
    assertTrue(dialog.contains("sessionMarketProjection(snapshot)"));
  }

  @Test
  void sliderDragStopsWhenTheMouseButtonIsReleasedOutsideTheComponent() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String slider =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingSliderV1.java");
    String root =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "UiRoot.java");

    assertFalse(dialog.contains("if (!Mouse.isButtonDown(0))"));
    assertTrue(dialog.contains("POINTER_RELEASE_GRACE_NANOS = 500_000_000L"));
    assertTrue(dialog.contains("pointerReleaseGraceStartedNanos"));
    assertTrue(slider.contains("event.kind() == UiInputEventV1.Kind.POINTER_UP && dragging"));
    assertTrue(slider.contains("dragging = false;"));
    assertTrue(slider.contains("if (!event.primaryButtonDown())"));
    assertTrue(
        root.contains("event.kind() == UiInputEventV1.Kind.POINTER_UP && pointerCapture != null"));
    assertTrue(root.contains("pointerCapture = null;"));
    assertFalse(root.contains("releasedCapture.notifyPointerCaptureCancelled()"));
    assertFalse(root.contains("if (!event.primaryButtonDown())"));
  }

  @Test
  void retainedRegionDispatchConsumesWholeFrameBatchInOrder() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String dispatcher =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "StarsectorUiInputDispatchV1.java");

    assertTrue(
        dialog.contains(
            "StarsectorUiInputDispatchV1.dispatchAll(root, position, events, workstationScale);"));
    assertTrue(dispatcher.contains("for (InputEventAPI event : events)"));
    assertTrue(dispatcher.contains("if (dispatchOne(root, host, event, contentScale))"));
    assertTrue(dispatcher.contains("event.consume();"));
    assertFalse(dispatcher.replaceAll("\\s+", " ").contains("event.consume(); return;"));
    assertTrue(dialog.contains("if (event.isMouseMoveEvent())"));
    assertTrue(dialog.contains("boolean modalOverlayOpen()"));
    assertTrue(dialog.contains("boolean modalInputActiveAtStart = modalOverlayOpen();"));
    assertTrue(dialog.contains("if (modalOverlayOpen())"));
  }

  @Test
  void stockChartUsesRetainedVisibleWindowAndAxisSpecificWheelDispatch() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String framework =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "PriceChartCanvasV1.java");
    String inputMapper =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "StarsectorUiInputMapperV1.java");
    String chart = methodBody(dialog, "private void buildWorkstationPriceChart(");
    String stockChart = methodBody(dialog, "private void buildStockPriceChart(");
    String axis = methodBody(dialog, "private List<LabelAPI> buildChartAxisLabels(");
    String wheel = methodBody(dialog, "private boolean dispatchStockPriceChartWheel(");

    assertTrue(chart.contains("buildStockPriceChart(x, y, width, height)"));
    assertTrue(
        stockChart.contains("stockPriceChartBuilder(instrumentId, actions, watchlistAction)"));
    assertTrue(stockChart.contains(".candles(candles)"));
    assertTrue(stockChart.contains("PriceChartOverlayProjectionV1.project("));
    assertTrue(
        framework.contains(
            "PriceChartProjectedSeriesV1.CandleV1 headerCandle = visible.get(selected);"));
    assertTrue(axis.contains("float tickCenter = plotLeft + plotWidth * progress;"));
    assertTrue(
        wheel.contains("StarsectorUiInputMapperV1.wheel(event, position, workstationScale)"));
    assertTrue(wheel.contains("priceChartUiRoot.dispatchInput(wheel)"));
    assertTrue(inputMapper.contains("event.isShiftDown()"));
    assertTrue(inputMapper.contains("event.isCtrlDown()"));
    assertTrue(
        framework.contains(
            "boolean control = event.hasModifier(UiInputEventV1.MODIFIER_CONTROL);"));
    assertTrue(
        framework.contains("boolean shift = event.hasModifier(UiInputEventV1.MODIFIER_SHIFT);"));
    assertFalse(dialog.contains("handleChartNavigationKey("));
    assertTrue(dialog.contains("Ctrl+wheel"));
  }

  @Test
  void actionButtonsWidenInsteadOfEllipsizingOrUsingTinyCodes() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String presenter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalSessionPresenterV1.java");
    String button = methodBody(dialog, "private ButtonAPI addWorkstationButtonAt(");
    String retainedButton =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "Button.java");
    String companyList =
        methodBody(dialog, "private CompanyRailContentV1 buildCompanyRailContent(");
    String navigation =
        methodBody(
            dialog,
            "private TradingWorkstationHeaderViewV1.Navigation workstationHeaderNavigation(");
    String navigationView =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingNavigationViewV1.java");
    String markets = methodBody(dialog, "private void buildWorkstationMarketList(");
    String tradeTicket = methodBody(dialog, "private void buildTradeTicket(");

    assertFalse(button.contains("setButtonFontVictor10()"));
    assertFalse(button.contains("holder.shortenString("));
    assertFalse(button.contains("compactButtonText("));
    assertTrue(button.contains("sourceText"));
    assertFalse(button.contains("WorkstationRegionId.BLOTTER"));
    assertFalse(button.contains("setForceProcessInput("));
    assertTrue(button.contains("positionHitRouter.register("));
    assertFalse(button.contains("region.id != WorkstationRegionId.TICKET"));
    assertTrue(
        retainedButton.contains(
            "UiTextLayoutEngineV1.layout(label, textStyle, widthLimit, context)"));
    assertFalse(retainedButton.contains("shortenString("));
    assertFalse(retainedButton.contains("compactButtonText("));
    assertTrue(companyList.contains("companyFactionFilterButtonText(),"));
    assertTrue(companyList.contains("companyIndustryFilterButtonText(),"));
    assertTrue(companyList.contains("companyStatusFilterButtonText(),"));
    assertFalse(companyList.contains("shortenString(companyFactionFilterButtonText()"));
    String industryFilterButtonText =
        methodBody(presenter, "String companyIndustryFilterButtonText()");
    assertTrue(industryFilterButtonText.contains("sxb.ui.market.filter.industry"));
    assertFalse(industryFilterButtonText.contains("sectorDisplayName(companyIndustryFilterId)"));
    assertFalse(industryFilterButtonText.contains("\"*\""));
    assertTrue(navigation.contains("new TradingNavigationViewV1.Item("));
    assertTrue(navigationView.contains("new Button("));
    assertTrue(navigationView.contains("WorkstationButtonRowLayoutV1.fit("));
    assertTrue(navigation.contains("OPTION_WORKSPACE_PREFIX"));
    assertTrue(navigation.contains("WorkspaceId.PORTHOLE"));
    assertTrue(navigation.contains("sxb.ui.nav.trade_director"));
    assertTrue(navigation.contains("sxb.ui.nav.index"));
    assertFalse(navigation.contains("OPTION_TOGGLE_CAMPAIGN_PAUSE"));
    assertFalse(navigation.contains("OPTION_TOGGLE_INSPECTOR"));
    assertFalse(navigation.contains("addWorkstationButtonAt("));
    assertFalse(markets.contains("sxb.ui.sort.label"));
    assertTrue(markets.contains("String[] labels = {changeLabel"));
    assertTrue(markets.contains("WorkstationButtonRowLayoutV1.fit("));
    assertTrue(tradeTicket.contains("TradingFormContentV1.row("));
    assertTrue(tradeTicket.contains("TradingFormContentV1.buttonCell("));
    assertTrue(tradeTicket.contains("new TradingFormContentV1.ActionV1("));
    assertFalse(tradeTicket.contains("addWorkstationButtonAt("));
  }

  @Test
  void retainedFormsUseInlineInputsInsteadOfEditValueButtonsAndDialogs() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewTradingControlsV1.java");
    String fixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingFormFixtureContentV1.java");
    String tradeTicket = methodBody(dialog, "private void buildTradeTicket(");
    String wallet = methodBody(dialog, "private TradingFormContentV1 accountActionTicketContent(");
    String exitPlan = methodBody(dialog, "private TradingFormContentV1 exitPlanFormContent(");
    String previewTicket = methodBody(fixture, "public static TradingTicketViewV1.Content ticket(");
    String previewAccount =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "AccountFixtureContentV1.java");
    String previewWallet =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "AccountFixtureContentV1.java");
    String previewExit = methodBody(fixture, "public static TradingFormContentV1 exitPlan(");

    assertTrue(tradeTicket.contains("TradingFormContentV1.textFieldCell("));
    assertTrue(tradeTicket.contains("\"ticket-quantity-input\""));
    assertTrue(tradeTicket.contains("\"ticket-price-input\""));
    assertFalse(tradeTicket.contains("\"ticket-quantity-edit\""));
    assertFalse(tradeTicket.contains("\"ticket-price-edit\""));
    assertTrue(wallet.contains("\"wallet-deposit-input\""));
    assertTrue(wallet.contains("\"wallet-withdraw-input\""));
    assertTrue(wallet.contains("OPTION_INLINE_DEPOSIT"));
    assertTrue(wallet.contains("OPTION_INLINE_WITHDRAW"));
    assertFalse(wallet.contains("OPTION_CUSTOM_DEPOSIT"));
    assertFalse(wallet.contains("OPTION_CUSTOM_WITHDRAW"));
    assertTrue(exitPlan.contains("\"exit-plan-percent-input\""));
    assertTrue(exitPlan.contains("\"exit-plan-price-input\""));
    assertTrue(exitPlan.contains("\"exit-plan-ratio-\" + ratio"));
    assertTrue(exitPlan.contains("OPTION_EXIT_PLAN_RATIO_PREFIX + ratio"));
    assertTrue(exitPlan.contains("\"exit-plan-quantity-edit\""));
    assertFalse(exitPlan.contains("\"exit-plan-ratio-slider\""));
    assertFalse(exitPlan.contains("\"exit-plan-oco-disabled\""));
    assertFalse(exitPlan.contains("\"exit-plan-percent-edit\""));
    assertFalse(exitPlan.contains("\"exit-plan-price-edit\""));

    assertTrue(preview.contains("TradingFormFixtureContentV1.ticket("));
    assertTrue(preview.contains("TradingFormFixtureContentV1.exitPlan("));
    assertTrue(preview.contains("TradingFormFixtureContentV1.numericInputDeposit("));
    assertTrue(previewTicket.contains("\"ticket-quantity-input\""));
    assertTrue(previewTicket.contains("\"ticket-price-input\""));
    assertFalse(previewTicket.contains("\"preview-ticket-"));
    assertFalse(previewTicket.contains("\"编辑数量\""));
    assertTrue(preview.contains("AccountFixtureContentV1.walletInspector("));
    assertTrue(previewAccount.contains("\"wallet-amount-input\""));
    assertTrue(previewAccount.contains("\"wallet-deposit-submit\""));
    assertFalse(previewWallet.contains("\"preview-wallet-custom-deposit\""));
    assertFalse(previewWallet.contains("\"preview-wallet-custom-withdraw\""));
    assertTrue(previewExit.contains("\"exit-plan-percent-input\""));
    assertTrue(previewExit.contains("\"exit-plan-price-input\""));
    assertTrue(previewExit.contains("\"exit-plan-ratio-100\""));
    assertTrue(previewExit.contains("\"exit-plan-quantity-edit\""));
    assertFalse(previewExit.contains("\"preview-exit-"));
    assertFalse(previewExit.contains("\"exit-plan-ratio-slider\""));
    assertFalse(previewExit.contains("\"exit-plan-percent-edit\""));
    assertTrue(dialog.contains("case EXIT_PLAN_QUANTITY_PERCENT ->"));
  }

  @Test
  void stockPriceChartRuntimeAndPreviewConsumeSharedRetainedView() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewChart =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewPriceChartV1.java");
    String chartFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "PriceChartFixtureContentV1.java");
    String stockChart = methodBody(dialog, "private void buildStockPriceChart(");
    String stockChartBuilder =
        methodBody(dialog, "private PriceChartContentV1.BuilderV1 stockPriceChartBuilder(");
    String install = methodBody(dialog, "private void installPriceChartView(");
    String render = methodBody(dialog, "private void renderRetainedPriceChart(");
    String createChart = methodBody(dialog, "private PriceChartViewV1 createStockPriceChartView(");

    assertTrue(stockChart.contains("stockPriceChartBuilder("));
    assertTrue(stockChartBuilder.contains("PriceChartContentV1.builder("));
    assertTrue(stockChart.contains("createStockPriceChartView("));
    assertTrue(createChart.contains("new PriceChartViewV1("));
    assertTrue(createChart.contains("setLeftSelectionSlide("));
    assertTrue(stockChart.contains("installPriceChartView("));
    assertTrue(stockChart.contains("projectedChartCandles(current, instrumentId)"));
    assertTrue(stockChart.contains("chartOverlayInputs(current, instrumentId)"));
    assertTrue(stockChart.contains("chartEventInputs(current, instrumentId)"));
    assertTrue(stockChart.contains("chartTradeSummaries(current, instrumentId)"));
    String history =
        methodBody(dialog, "private List<CommittedPriceSampleV1> committedPriceHistory(");
    assertTrue(history.contains("readPriceHistory("));
    assertFalse(dialog.contains("PreviewPriceChartV1"));
    assertTrue(stockChartBuilder.contains("leftToolbarCaption("));
    assertTrue(stockChartBuilder.contains("rightToolbarCaption("));
    assertTrue(dialog.contains("sxb.ui.chart.group.period"));
    assertTrue(dialog.contains("sxb.ui.chart.group.controls"));
    assertTrue(install.contains("new UiRoot(view)"));
    assertTrue(
        render.contains("paintRetainedRoot(priceChartUiRoot, renderContext, viewport, alphaMult)"));
    assertTrue(dialog.contains("renderRetainedPriceChart(alpha)"));
    assertTrue(dialog.contains("dispatchRetainedViewEvents(priceChartUiRoot, events);"));
    assertTrue(
        preview.contains("PreviewPriceChartV1.draw(graphics, layout.chart(), frameTimeNanos);"));
    assertFalse(preview.contains("private static void drawChart("));
    assertTrue(previewChart.contains("new PriceChartViewV1("));
    assertTrue(previewChart.contains("PriceChartFixtureContentV1.create("));
    assertFalse(previewChart.contains("PriceChartContentV1.builder("));
    assertTrue(chartFixture.contains("PriceChartContentV1.builder("));
    assertTrue(chartFixture.contains("leftToolbarCaption("));
    assertTrue(chartFixture.contains("rightToolbarCaption("));
    assertTrue(chartFixture.contains("PriceChartOverlayProjectionV1.Kind"));
  }

  @Test
  void stockContextHeaderRuntimeAndPreviewConsumeSharedRetainedView() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewHeader =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewContextHeaderV1.java");
    String build = methodBody(dialog, "private void buildWorkstationQuoteRegion(");
    String refresh = methodBody(dialog, "private void refreshWorkstationQuoteRegion(");
    String content =
        methodBody(dialog, "private ContextHeaderContentV1 stockContextHeaderContent(");
    String render = methodBody(dialog, "private void renderRetainedContextHeader(");

    assertTrue(build.contains("installContextHeaderView("));
    assertTrue(dialog.contains("new ContextHeaderViewV1("));
    assertTrue(dialog.contains("renderRetainedContextHeader(alpha);"));
    assertTrue(dialog.contains("dispatchRetainedViewEvents(contextHeaderUiRoot, events);"));
    assertTrue(refresh.contains("contextHeaderView.updateContent(stockContextHeaderContent())"));
    assertTrue(
        render.contains(
            "paintRetainedRoot(contextHeaderUiRoot, renderContext, viewport, alphaMult)"));
    assertFalse(content.contains("case OVERVIEW:"));
    assertTrue(content.contains("case INSTRUMENT:"));
    assertTrue(content.contains("case MARKETS:"));
    assertTrue(content.contains("case ORDERS:"));
    assertTrue(content.contains("case ACCOUNT:"));
    assertTrue(content.contains("case COMPANY_RESEARCH:"));
    assertTrue(content.contains("case DIAGNOSTICS:"));
    assertFalse(content.contains("snapshot.tick()"));
    assertTrue(
        preview.contains("PreviewContextHeaderV1.contentFor(workspace.name(), orderHistory)"));
    assertFalse(preview.contains("drawQuote("));
    assertFalse(preview.contains("drawSecondaryHeader("));
    assertFalse(preview.contains("headerTitle("));
    assertTrue(previewHeader.contains("new ContextHeaderViewV1("));
    assertTrue(previewHeader.contains("ContextHeaderFixtureContentV1.trading("));
    assertTrue(previewHeader.contains("ContextHeaderFixtureContentV1.markets("));
    assertTrue(previewHeader.contains("ContextHeaderFixtureContentV1.orders("));
    assertTrue(previewHeader.contains("ContextHeaderFixtureContentV1.account("));
    assertTrue(previewHeader.contains("ContextHeaderFixtureContentV1.company("));
    assertTrue(previewHeader.contains("ContextHeaderFixtureContentV1.diagnostics("));
  }

  @Test
  void stockMarketRailRuntimeAndPreviewConsumeSharedRetainedView() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewRail = read("tools/ui_preview/org/sectorbourse/preview/PreviewMarketRailV1.java");
    String build = methodBody(dialog, "private void buildRetainedMarketRail(");
    String content = methodBody(dialog, "private MarketRailContentV1 buildMarketRailContent(");
    String refresh = methodBody(dialog, "private boolean updateWorkstationMarketRows(");
    String render = methodBody(dialog, "private void renderRetainedMarketRail(");

    assertTrue(build.contains("new MarketRailViewV1("));
    assertTrue(build.contains("new UiRoot(marketRailView)"));
    assertTrue(build.contains("marketRailUiRoot.registerFocusTarget(target)"));
    assertTrue(dialog.contains("buildRetainedMarketRail();"));
    assertTrue(dialog.contains("renderRetainedMarketRail(alpha);"));
    assertTrue(dialog.contains("dispatchRetainedViewEvents(marketRailUiRoot, events);"));
    assertTrue(refresh.contains("marketRailView.updateContent(buildMarketRailContent())"));
    assertTrue(
        render.contains("paintRetainedRoot(marketRailUiRoot, renderContext, viewport, alphaMult)"));
    assertTrue(content.contains("isStockRailAssetFilter("));
    assertTrue(content.contains("MarketRailViewV1.rowCapacity("));
    assertTrue(content.contains("instrumentDisplayName("));
    assertTrue(content.contains("priceText(market.snapshot().cleanMark())"));
    assertTrue(content.contains("marketRailMetaText("));
    assertFalse(content.contains("Sparkline"));
    assertTrue(content.contains("OPTION_SELECT_MARKET_PREFIX"));
    assertFalse(dialog.contains("drawWatchlistSparklines("));
    assertTrue(preview.contains("PreviewMarketRailV1.draw("));
    assertFalse(preview.contains("private static void drawWatchlist("));
    assertFalse(preview.contains("drawWatchlistToggleOverlay("));
    assertFalse(preview.contains("private static void drawSparkline("));
    assertTrue(previewRail.contains("new MarketRailViewV1("));
    assertTrue(previewRail.contains("MarketRailFixtureContentV1.create("));
    assertFalse(previewRail.contains("sparkline("));
    assertTrue(previewRail.contains("UiRoot root = new UiRoot(view)"));
  }

  @Test
  void companyRailRuntimeAndPreviewConsumeSharedRetainedView() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewRail =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewCompanyRailV1.java");
    String companyRailFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyRailFixtureContentV1.java");
    String scene =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingWorkstationProductionSceneV1.java");
    String view =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyRailViewV1.java");
    String build = methodBody(dialog, "private void buildRetainedCompanyRail(");
    String content = methodBody(dialog, "private CompanyRailContentV1 buildCompanyRailContent(");
    String refresh = methodBody(dialog, "private boolean refreshCompanyRailContentInPlace(");
    String rows = methodBody(dialog, "private boolean updateWorkstationCompanyRows(");
    String render = methodBody(dialog, "private void renderRetainedCompanyRail(");

    assertTrue(build.contains("new CompanyRailViewV1("));
    assertTrue(build.contains("new UiRoot(companyRailView)"));
    assertTrue(build.contains("syncCompanyRailFocusTargets()"));
    assertTrue(dialog.contains("renderRetainedCompanyRail(alpha);"));
    assertTrue(dialog.contains("dispatchRetainedViewEvents(companyRailUiRoot, events);"));
    assertTrue(
        refresh.contains("companyRailView.updateContent(buildCompanyRailContent(viewHeight))"));
    assertTrue(
        refresh.contains("lastWorkstationDataFingerprint = session.workstationDataFingerprint()"));
    assertTrue(rows.contains("companyRailView.updateContent(buildCompanyRailContent(viewHeight))"));
    assertTrue(
        render.contains(
            "paintRetainedRoot(companyRailUiRoot, renderContext, viewport, alphaMult)"));
    assertTrue(content.contains("new CompanyRailContentV1.SearchV1("));
    assertTrue(content.contains("CompanyRailViewV1.rowCapacity("));
    assertTrue(content.contains("viewHeight, filtersActive, selectionCount, false"));
    assertTrue(content.contains("OPTION_COMPANY_FACTION_CYCLE"));
    assertTrue(content.contains("OPTION_COMPANY_INDUSTRY_CYCLE"));
    assertTrue(content.contains("OPTION_COMPANY_STATUS_CYCLE"));
    assertTrue(content.contains("companySelectionDisplayName("));
    assertTrue(content.contains("companySelectionStatusTone("));
    assertFalse(dialog.contains("CompanySearchFieldPluginV1"));
    assertFalse(dialog.contains("companySearchPlugin"));
    assertTrue(view.contains("new TradingTextFieldV1("));
    assertTrue(view.contains("public boolean updateContent(CompanyRailContentV1 next)"));
    assertTrue(view.contains("rowPoolSize = Math.max(1, rowCapacity(height, false, 0, true))"));
    assertTrue(preview.contains("PreviewCompanyRailV1.draw("));
    assertFalse(preview.contains("private static void drawCompanyList("));
    assertTrue(previewRail.contains("new CompanyRailViewV1("));
    assertTrue(previewRail.contains("CompanyRailFixtureContentV1.create("));
    assertTrue(previewRail.contains("CompanyRailFixtureContentV1.popover("));
    assertFalse(previewRail.contains("CompanyRailContentV1.builder("));
    assertTrue(previewRail.contains("UiRoot root = new UiRoot(view)"));
    assertTrue(
        companyRailFixture.contains("TradingWorkstationProductionSceneV1.buildCompanyRail("));
    assertTrue(scene.contains("CompanyRailFixtureContentV1.create("));
    assertTrue(scene.contains("CompanyRailFixtureContentV1.popover("));
  }

  @Test
  void companyActionsAndDiagnosticsRuntimeAndPreviewConsumeSharedRetainedPanels()
      throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewPanels =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewSecondarySidePanelsV1.java");
    String companyInspectorFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyInspectorFixtureContentV1.java");
    String diagnosticsFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "DiagnosticsFixtureContentV1.java");
    String companyRender = methodBody(dialog, "private void renderCompanySidePanel(");
    String companyInspector =
        methodBody(dialog, "private CompanyInspectorContentV1 companyInspectorContent(");
    String diagnosticsRender = methodBody(dialog, "private void renderDiagnosticsSidePanel(");
    String diagnosticsContent =
        methodBody(dialog, "private TradingFormContentV1 diagnosticsSidePanelContent(");

    assertTrue(companyRender.contains("new CompanyInspectorViewV1("));
    assertTrue(companyRender.contains("companyInspectorContent(snapshot)"));
    assertFalse(companyRender.contains("buildTradingPanelView("));
    assertTrue(companyInspector.contains("new CompanyInspectorContentV1.QuoteV1("));
    assertTrue(companyInspector.contains("new CompanyInspectorContentV1.HoldingV1("));
    assertTrue(companyInspector.contains("new CompanyInspectorContentV1.StatusV1("));
    assertTrue(previewPanels.contains("new CompanyInspectorViewV1("));
    assertTrue(dialog.contains("new TradingPanelViewV1("));
    assertFalse(companyRender.contains("TooltipMakerAPI"));
    assertTrue(companyInspector.contains("catalogCompanyInspectorContent("));
    assertTrue(companyInspector.contains("sxb.ui.market.enter_trade"));
    assertTrue(companyInspector.contains("OPTION_WORKSPACE_PREFIX"));
    assertTrue(companyInspector.contains("session.companySelectionStatusText("));
    assertFalse(dialog.contains("appendDividendSideBlocks("));
    assertFalse(dialog.contains("OPTION_DIVIDEND_CONFIRM"));
    assertFalse(dialog.contains("OPTION_DIVIDEND_CANCEL"));
    assertFalse(dialog.contains("OPTION_DIVIDEND_PAY_PREFIX"));
    assertFalse(dialog.contains("dividendCommandPort"));
    assertTrue(
        diagnosticsRender.contains(
            "buildTradingPanelView(width, height, diagnosticsSidePanelContent(), 8, 5)"));
    assertFalse(diagnosticsRender.contains("TooltipMakerAPI"));
    assertTrue(diagnosticsContent.contains("OPTION_EXPORT_DIAGNOSTICS"));
    assertTrue(diagnosticsContent.contains("OPTION_TEST_PREFIX + action.id()"));
    assertTrue(diagnosticsContent.contains("formatTestActionLabel(action)"));
    assertFalse(diagnosticsContent.contains("TooltipMakerAPI"));
    assertTrue(preview.contains("PreviewSecondarySidePanelsV1.drawCompany("));
    assertTrue(preview.contains("PreviewSecondarySidePanelsV1.drawDiagnostics("));
    assertFalse(preview.contains("drawButton(graphics, left, top + 236f"));
    assertTrue(previewPanels.contains("new TradingPanelViewV1("));
    assertTrue(previewPanels.contains("CompanyInspectorFixtureContentV1.create("));
    assertTrue(companyInspectorFixture.contains("new CompanyInspectorContentV1.QuoteV1("));
    assertTrue(previewPanels.contains("DiagnosticsFixtureContentV1.side("));
    assertTrue(diagnosticsFixture.contains("sxb.diagnostic.export"));
    assertTrue(diagnosticsFixture.contains("sxb.company.migration.review"));
    assertTrue(diagnosticsFixture.contains("sxb.test:scenario-1"));
  }

  @Test
  void diagnosticsMainRuntimeAndPreviewConsumeSharedRetainedReadOnlyView() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String attributionPanel =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "ParticipantAttributionPanelV1.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewData =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewReadOnlyDataV1.java");
    String diagnosticsFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "DiagnosticsFixtureContentV1.java");
    String build = methodBody(dialog, "private void buildSecondaryWorkspaceContent(");
    String content = methodBody(dialog, "private ReadOnlyDataContentV1 diagnosticsMainContent(");
    String timeline = methodBody(dialog, "private void appendDiagnosticsRiskTimelineBlocks(");
    String attributionBlocks = methodBody(attributionPanel, "void appendDiagnosticsBlocks(");
    String attributionSources = methodBody(attributionPanel, "void appendDiagnosticSourceBlocks(");
    String previewDiagnostics =
        methodBody(previewData, "static ReadOnlyDataContentV1 diagnosticsContent(");

    assertTrue(build.contains("workspace == WorkspaceId.DIAGNOSTICS"));
    assertTrue(build.contains("content = diagnosticsMainContent(current);"));
    assertTrue(build.contains("new PortholeDeckViewV1("));
    assertTrue(build.contains("portholeDeckContent(current)"));
    assertTrue(build.contains("buildReadOnlyDataView(visibleWidth, height, content, false);"));
    assertFalse(content.contains("TooltipMakerAPI"));
    assertFalse(dialog.contains("buildDiagnosticTicket("));
    assertFalse(dialog.contains("renderWorkstationDiagnostics("));
    assertTrue(content.contains("ReadOnlyDataContentV1.BlockV1"));
    assertTrue(content.contains("lastRuntimeFailureCode"));
    assertTrue(content.contains("appendDiagnosticsRiskTimelineBlocks(blocks, snapshot)"));
    assertTrue(content.contains("appendDiagnosticsBlocks(blocks, selected.get())"));
    assertTrue(content.contains("testTools"));
    assertTrue(content.contains("activeScenarioSummary()"));
    assertTrue(
        timeline.contains("RiskEventTimelineViewV1 timeline = session.riskTimeline(snapshot);"));
    assertTrue(
        timeline.contains("for (RiskEventTimelineViewV1.EventV1 event : timeline.events())"));
    assertTrue(timeline.contains("riskEventLine(event)"));
    assertTrue(attributionBlocks.contains("ReadOnlyDataContentV1.text("));
    assertTrue(attributionBlocks.contains("appendDiagnosticSourceBlocks(blocks, model)"));
    assertTrue(attributionSources.contains("sxb.ui.attribution.diagnostics.truncated"));
    assertTrue(attributionSources.contains("sxb.ui.risk.more"));
    assertFalse(attributionBlocks.contains("TooltipMakerAPI"));
    assertFalse(attributionPanel.contains("void renderDiagnostics("));
    assertTrue(preview.contains("PreviewReadOnlyDataV1.diagnosticsContent()"));
    assertFalse(preview.contains("drawDiagnosticsMain("));
    assertTrue(previewDiagnostics.contains("DiagnosticsFixtureContentV1.page("));
    assertTrue(diagnosticsFixture.contains("运行状态"));
    assertTrue(diagnosticsFixture.contains("风险与订单事件"));
    assertTrue(diagnosticsFixture.contains("NPC 归因诊断"));
    assertTrue(diagnosticsFixture.contains("ReadOnlyDataContentV1.ToneV1.NEGATIVE"));
  }

  @Test
  void legacyOverviewAliasesTradeWithoutSeventhTooltipPage() throws IOException {
    String workspace = read("src/main/java/org/sectorbourse/ui/WorkspaceId.java");
    String navigation = read("src/main/java/org/sectorbourse/ui/NavigationState.java");
    String settings = read("src/main/java/org/sectorbourse/ui/TerminalDisplaySettingsV1.java");
    String adapterSettings =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "StarsectorCreditAmountDisplaySettings.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String attributionPanel =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "ParticipantAttributionPanelV1.java");
    String header =
        methodBody(
            dialog,
            "private TradingWorkstationHeaderViewV1.Navigation workstationHeaderNavigation(");

    assertTrue(workspace.contains("return workspace == OVERVIEW ? INSTRUMENT : workspace;"));
    assertTrue(navigation.contains("WorkspaceId.canonicalForNavigation("));
    assertTrue(navigation.contains("WorkspaceId.INSTRUMENT"));
    assertTrue(settings.contains("WorkspaceId.canonicalForNavigation("));
    assertTrue(
        adapterSettings.contains(
            "StarsectorTerminalDisplaySettingsResolverV1.INSTANCE.resolve(toTyped(merged))"));
    assertTrue(
        dialog.contains("WorkspaceId.canonicalForNavigation(displaySettings.initialWorkspace())"));
    assertTrue(dialog.contains("return WorkspaceId.canonicalForNavigation(workspace);"));
    assertFalse(dialog.contains("WorkspaceId.OVERVIEW"));
    assertFalse(header.contains("visible.add(WorkspaceId.OVERVIEW)"));
    assertTrue(header.contains("visible.add(WorkspaceId.INSTRUMENT)"));
    for (String removed :
        new String[] {
          "private void renderWorkstationOverview(",
          "private void renderWorkstationQuote(",
          "private void renderWorkstationAccount(",
          "private void renderWorkstationRisk(",
          "private void renderCircuitBreakerEvidence(",
          "private void renderRiskEventTimeline(",
          "private void buildWorkstationCompanySnapshot(",
          "private void buildContextSidePanel(",
          "private void renderAccountPositionTable(",
          "AccountPositionTableRendererV1",
          "PARTICIPANT_ATTRIBUTION_PALETTE"
        }) {
      assertFalse(dialog.contains(removed), removed);
    }
    assertFalse(attributionPanel.contains("TooltipMakerAPI"));
    assertFalse(attributionPanel.contains("Palette"));
    assertFalse(attributionPanel.contains("sxb.ui.attribution.title"));
    assertTrue(attributionPanel.contains("appendDiagnosticsBlocks("));
    assertTrue(attributionPanel.contains("ReadOnlyDataContentV1"));
  }

  @Test
  void orderTicketRuntimeAndPreviewUseGroupedSemanticSections() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewTradingControlsV1.java");
    String fixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingFormFixtureContentV1.java");
    String tradeTicket = methodBody(dialog, "private void buildTradeTicket(");
    String previewTicket = methodBody(fixture, "public static TradingTicketViewV1.Content ticket(");

    String[] runtimeGroups = {
      "\"ticket-quote\"", "\"ticket-direction\"", "\"ticket-order\"", "\"ticket-action\""
    };
    String[] previewGroups = {
      "\"ticket-quote\"", "\"ticket-direction\"", "\"ticket-order\"", "\"ticket-action\""
    };
    for (String group : runtimeGroups) {
      assertTrue(tradeTicket.contains(group), "runtime ticket missing grouped section " + group);
    }
    for (String group : previewGroups) {
      assertTrue(previewTicket.contains(group), "preview ticket missing grouped section " + group);
    }
    assertTrue(tradeTicket.contains("TradingFormContentV1.group("));
    assertTrue(previewTicket.contains("TradingFormContentV1.group("));
    assertTrue(preview.contains("TradingFormFixtureContentV1.ticket("));
  }

  @Test
  void suspendedQuoteExplainsMissingCurrentEconomyCoverage() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");

    assertTrue(dialog.contains("instrumentStatusWithReason(market)"));
    assertTrue(dialog.contains("!market.participantContext().isPresent()"));
    assertTrue(dialog.contains("SUSPENDED / NO CURRENT ECONOMY COVERAGE"));
  }

  @Test
  void chartEventMarkersUseOnlyCommittedPublicSignals() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String canvas =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "PriceChartCanvasV1.java");

    assertTrue(dialog.contains("PriceChartEventMarkerProjectionV1.project("));
    assertTrue(dialog.contains("participantContext().get().sourceSignals()"));
    assertTrue(dialog.contains("signal.effectivePressureDeltaBps().minorUnits()"));
    assertTrue(dialog.contains("drawChartEventMarkers("));
    assertFalse(dialog.contains("sxb.ui.chart.help.events"));
    assertTrue(preview.contains("PreviewPriceChartV1.draw("));
    assertTrue(canvas.contains("PriceChartEventMarkerProjectionV1.project("));
    assertTrue(canvas.contains("PriceChartBarGeometryV1.centerX("));
    assertFalse(preview.contains("◆ 公开事件"));
  }

  @Test
  void chartTradeMarkersUseLargeRoundedDrawnBadges() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String marker = methodBody(dialog, "private void drawChartTradeMarker(");
    String rounded = methodBody(dialog, "private static void drawFilledRoundedRect(");
    String glyph = methodBody(dialog, "private static void drawChartMarkerGlyph(");

    assertTrue(dialog.contains("drawChartTradeMarker("));
    assertTrue(dialog.contains("snapshot.account().recentFills()"));
    assertFalse(dialog.contains("snapshot.fills()"));
    assertTrue(marker.contains("float size = 16f"));
    assertTrue(marker.contains("Color.BLACK"));
    assertTrue(marker.contains("drawFilledRoundedRect("));
    assertTrue(rounded.contains("GL11.GL_TRIANGLE_FAN"));
    assertTrue(rounded.contains("GL11.glVertex2f(x + safeWidth - safeRadius, y)"));
    assertTrue(glyph.contains("GL11.GL_LINES"));
    assertFalse(glyph.contains("SmallAsciiGlyphAtlasV1"));
  }

  @Test
  void bottomStripIsRemovedWhileAccountKeepsUsefulLedgerTabs() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewData =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewReadOnlyDataV1.java");
    String accountFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "AccountFixtureContentV1.java");

    assertFalse(dialog.contains("activityTrayContent("));
    assertFalse(dialog.contains("buildWorkstationBlotter("));
    assertFalse(dialog.contains("WorkstationRegionId.BLOTTER"));
    assertFalse(preview.contains("TradingWorkstationSurfaceV1.BLOTTER"));
    assertTrue(dialog.contains("AccountActivityModeV1.tabSet()"));
    assertTrue(dialog.contains("case CALENDAR -> accountCalendarBody(snapshot)"));
    assertTrue(dialog.contains("ACCOUNT_ACTIVITY_TABS.labels(session::label)"));
    assertTrue(dialog.contains("accountActivityContent("));
    assertTrue(dialog.contains("blocks.addAll(activity.blocks())"));
    assertFalse(dialog.contains("buildSecondaryWorkspaceActivity("));
    assertFalse(dialog.contains("renderCompanyActivity("));
    assertFalse(dialog.contains("renderDiagnosticsActivity("));
    assertTrue(preview.contains("PreviewSecondarySidePanelsV1.drawCompany("));
    assertTrue(
        read("tools/ui_preview/org/sectorbourse/preview/PreviewSecondarySidePanelsV1.java")
            .contains("boolean candidate"));
    assertFalse(preview.contains("PreviewReadOnlyDataV1.unifiedTrayContent("));
    assertFalse(preview.contains("PreviewReadOnlyDataV1.secondaryTrayContent("));
    assertTrue(previewData.contains("AccountFixtureContentV1.dashboard("));
    assertTrue(accountFixture.contains("\"账本流水\""));
    assertTrue(accountFixture.contains("\"交易日历\""));
    assertTrue(accountFixture.contains("\"风险事件\""));
  }

  @Test
  void runtimeAndPreviewShareContextTrayAndSemanticRiskContracts() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewHeader =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewContextHeaderV1.java");
    String contextHeaderFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "ContextHeaderFixtureContentV1.java");
    String chartFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "PriceChartFixtureContentV1.java");
    String previewRail = read("tools/ui_preview/org/sectorbourse/preview/PreviewMarketRailV1.java");
    String marketRailFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "MarketRailFixtureContentV1.java");
    String marketFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "MarketScreenerFixtureContentV1.java");
    String previewReadOnly =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewReadOnlyDataV1.java");
    String accountFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "AccountFixtureContentV1.java");
    String previewSide =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewSecondarySidePanelsV1.java");
    String diagnosticsFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "DiagnosticsFixtureContentV1.java");
    String previewControls =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewTradingControlsV1.java");
    String tradingFixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingFormFixtureContentV1.java");

    String markets =
        methodBody(dialog, "private ContextHeaderContentV1.BuilderV1 marketContextHeaderContent(");
    String orders =
        methodBody(dialog, "private ContextHeaderContentV1.BuilderV1 ordersContextHeaderContent(");
    String account =
        methodBody(dialog, "private ContextHeaderContentV1.BuilderV1 accountContextHeaderContent(");
    String company =
        methodBody(dialog, "private ContextHeaderContentV1.BuilderV1 companyContextHeaderContent(");
    String diagnostics =
        methodBody(
            dialog, "private ContextHeaderContentV1.BuilderV1 diagnosticsContextHeaderContent(");
    String contextRisk =
        methodBody(dialog, "private static ContextHeaderContentV1.ToneV1 contextHeaderRiskTone(");
    String formRisk = methodBody(dialog, "private TradingFormContentV1.ToneV1 riskTone(");
    String readOnlyRisk =
        methodBody(dialog, "private ReadOnlyDataContentV1.ToneV1 readOnlyRiskTone(");
    String companyTone =
        methodBody(dialog, "private CompanyRailContentV1.ToneV1 companySelectionStatusTone(");
    String positionCard = methodBody(dialog, "private TradingFormContentV1 positionCardContent(");
    String ticket = methodBody(dialog, "private void buildTradeTicket(");

    assertTrue(markets.contains("projection.sectorAggregates"));
    assertTrue(markets.contains("sxb.ui.market.listed_companies"));
    assertTrue(markets.contains(".detailRight(right, ContextHeaderContentV1.ToneV1.INFO)"));
    assertTrue(orders.contains("if (session.terminalOrderHistory)"));
    assertTrue(orders.contains("appendCount(summary"));
    assertTrue(orders.contains("sxb.ui.orders.history_summary"));
    assertTrue(account.contains("sxb.ui.runtime.margin_ratio"));
    assertTrue(company.contains("validObservationWindows()"));
    assertTrue(company.contains("sxb.ui.company.coverage"));
    assertTrue(company.contains("sxb.ui.company.not_listed_short"));
    assertTrue(diagnostics.contains("status.writePipelineEnabled()"));
    assertTrue(diagnostics.contains("sxb.ui.status.save_ready"));
    assertFalse(diagnostics.contains("shortId("));
    assertFalse(diagnostics.contains("ContextHeaderContentV1.ActionV1"));
    assertTrue(contextRisk.contains("ContextHeaderContentV1.ToneV1.SUCCESS"));
    assertTrue(contextRisk.contains("ContextHeaderContentV1.ToneV1.CRITICAL"));
    assertFalse(contextRisk.contains("riskStateColor("));
    assertTrue(formRisk.contains("TradingFormContentV1.ToneV1.SUCCESS"));
    assertTrue(formRisk.contains("TradingFormContentV1.ToneV1.CRITICAL"));
    assertTrue(readOnlyRisk.contains("ReadOnlyDataContentV1.ToneV1.SUCCESS"));
    assertTrue(readOnlyRisk.contains("ReadOnlyDataContentV1.ToneV1.CRITICAL"));
    assertTrue(companyTone.contains("CompanyRailContentV1.ToneV1.SUCCESS"));
    assertTrue(companyTone.contains("CompanyRailContentV1.ToneV1.CRITICAL"));
    assertTrue(positionCard.contains("presenter.selectedPositionHasPosition"));
    assertTrue(positionCard.contains("presenter.hasSelectedPositionLiquidationPrice"));
    assertTrue(positionCard.contains("sxb.ui.position.liquidation_none"));
    assertTrue(positionCard.contains("sxb.ui.position.liquidation_triggered"));
    assertTrue(ticket.contains("presenter.hasSelectedSpreadRaw"));

    assertTrue(previewHeader.contains("ContextHeaderFixtureContentV1."));
    assertTrue(contextHeaderFixture.contains("ContextHeaderContentV1.ToneV1.SUCCESS"));
    assertTrue(contextHeaderFixture.contains("领涨 晶格材料"));
    assertTrue(contextHeaderFixture.contains("历史订单只读"));
    assertTrue(contextHeaderFixture.contains("数据覆盖率 92.4%"));
    assertTrue(contextHeaderFixture.contains("保存可用 · 写入已开启"));
    assertTrue(
        chartFixture.contains(
            "PriceChartViewportV1 viewport = PriceChartViewportV1.initial(candles.size())"));
    assertTrue(chartFixture.contains(".initialViewport(viewport)"));
    assertFalse(chartFixture.contains("create(candles.size(), 90)"));
    assertTrue(previewRail.contains("MarketRailFixtureContentV1.create("));
    assertTrue(
        marketRailFixture.contains(
            "action(\"sxb.market.group.faction\", \"势力\", true, grouped, false"));
    assertFalse(previewRail.contains("\"[\" + GROUPED_FACTIONS"));
    assertFalse(marketFixture.contains("boolean selected = index == 0"));
    assertFalse(marketFixture.contains("\"preview-sector-row-0\""));
    assertTrue(accountFixture.contains("账本流水"));
    assertFalse(previewReadOnly.contains("游戏日 124   工业投产"));
    assertFalse(previewReadOnly.contains("警告 · 保证金"));
    assertTrue(diagnosticsFixture.contains("sxb.company.migration.review"));
    assertTrue(previewSide.contains("Boolean.getBoolean(\"sxb.preview.testTools\")"));
    assertTrue(previewControls.contains("TradingFormFixtureContentV1.ticket("));
    assertTrue(tradingFixture.contains("价差 1.20"));
    assertFalse(preview.contains("PreviewReadOnlyDataV1.secondaryTrayContent("));
  }

  @Test
  void terminalUsesLoadedPlayerTradingDefaults() throws IOException {
    String loader =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "StarsectorTerminalTradingSettings.java");
    String launcher =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalLauncher.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String ticketFactory =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/trading/"
                + "CashOrderTicketFactoryV1.java");

    assertTrue(loader.contains("LunaSettingsBridge.load"));
    assertTrue(
        loader.contains(
            "StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveTerminalTrading"));
    assertFalse(loader.contains("\"walletDepositCredits\""));
    assertFalse(loader.contains("\"stopLossPercent\""));
    assertFalse(loader.contains("BigDecimal"));
    assertTrue(launcher.contains("StarsectorTerminalTradingSettings.load()"));
    assertTrue(dialog.contains("tradingSettings.walletDepositCredits()"));
    assertTrue(dialog.contains("tradingSettings.walletWithdrawalCredits()"));
    assertTrue(dialog.contains("tradingSettings.primaryOrderQuantity()"));
    assertTrue(dialog.contains("tradingSettings.secondaryOrderQuantity()"));
    assertTrue(dialog.contains("tradingSettings.stopTriggerDiscountBps()"));
    assertTrue(ticketFactory.contains("settings.stopProtectionBps()"));
    assertTrue(dialog.contains("ticketEffectiveMarginLeverageHalfUnits"));
    assertTrue(dialog.contains("? effectiveTicketMarginLeverage()"));
    assertFalse(dialog.contains("? ticketMarginLeverage"));
  }

  @Test
  void freshBootstrapUsesClassifiedNpcEquityInsteadOfTemporaryCommodityInstruments()
      throws IOException {
    String bootstrap =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/"
                + "StarsectorFreshSessionBootstrap.java");

    assertTrue(bootstrap.contains("StarsectorNpcEquityBootstrapClientV1"));
    assertTrue(bootstrap.contains("economyObserver.observe(sector)"));
    assertTrue(bootstrap.contains("assembleCompanyDayInitialization("));
    assertTrue(bootstrap.contains("companyDayInitialization"));
    assertTrue(
        bootstrap.contains(
            "CompanyCatalogV1 staticCatalog = CompanyCatalogSettings.loadCanonical()"));
    assertFalse(bootstrap.contains("StarsectorEconomyCompanyProjectionAdapterV1"));
    assertFalse(bootstrap.contains("StarsectorCompanyObservationFactoryV1"));
    assertFalse(bootstrap.contains("EconomyCompanyProjectionService"));
    assertFalse(bootstrap.contains("encodeCompanyDayInitialization("));
    assertFalse(bootstrap.contains("completeObservation("));
    assertFalse(bootstrap.contains("shutdownEvidence"));
    assertTrue(bootstrap.contains("companyCatalog,"));
    assertFalse(bootstrap.contains("commodity-"));
    assertFalse(bootstrap.contains("GameCommodityObservation"));
  }

  @Test
  void companyInclusionSettingsFeedFreshAndNextDayProjectionPolicies() throws IOException {
    String settings = read("mod/sector_bourse/data/config/sector_bourse/settings.json");
    String loader =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "StarsectorCompanySettings.java");
    String bootstrap =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/"
                + "StarsectorFreshSessionBootstrap.java");
    String adapter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "StarsectorCampaignStartSettings.java");
    String dayOpen =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                + "StarsectorMarketDayOpenSource.java");

    assertTrue(settings.contains("\"includePlayerOwned\": true"));
    assertTrue(settings.contains("\"includeNonFunctional\": false"));
    assertTrue(settings.contains("\"includeBuilding\": false"));
    assertTrue(settings.contains("\"includeUpgrading\": false"));
    assertFalse(loader.contains("\"includePlayerOwned\""));
    assertFalse(loader.contains("\"includeNonFunctional\""));
    assertFalse(loader.contains("\"includeBuilding\""));
    assertFalse(loader.contains("\"includeUpgrading\""));
    assertFalse(loader.contains("\"bootstrapSharesOutstandingBillions\""));
    assertFalse(loader.contains("BigDecimal"));
    assertTrue(loader.contains("LunaSettingsBridge.load"));
    assertTrue(
        loader.contains("StarsectorPlayerSettingsPolicyProjectionV1.INSTANCE.resolveCompany"));
    assertTrue(loader.contains("EconomyCompanyProjectionPolicyV1"));
    assertTrue(loader.contains("SxbNpcEquityBootstrapPlanValuationPolicyViewV1T"));
    assertTrue(adapter.contains("LunaSettingsBridge.load"));
    assertTrue(adapter.contains("projection.freezeCurrent(mergedSettingsJson)"));
    assertFalse(adapter.contains("StarsectorCompanySettings"));
    assertTrue(bootstrap.contains("StarsectorCampaignStartSettings.loadCurrent()"));
    assertTrue(bootstrap.contains("campaignStartConfiguration.companyProjectionPolicy()"));
    assertTrue(bootstrap.contains("campaignStartConfiguration.bootstrapFallbackPrice()"));
    assertTrue(bootstrap.contains("economyObserver.observe(sector)"));
    assertTrue(bootstrap.contains("assembleCompanyDayInitialization("));
    assertTrue(bootstrap.contains("Optional.ofNullable(fallback)"));
    assertFalse(bootstrap.contains("StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE.project"));
    assertTrue(dayOpen.contains("CampaignStartConfigurationV1 configuration"));
    assertTrue(dayOpen.contains("configuration.companyProjectionPolicy()"));
    assertTrue(dayOpen.contains("configuration.bootstrapSharesOutstandingUnits()"));
    assertTrue(dayOpen.contains("configuration.bootstrapFallbackPrice()"));
    assertTrue(dayOpen.contains("resolveValuationPolicy("));
    assertTrue(dayOpen.contains("projectionPolicy"));
  }

  @Test
  void campaignClockScriptUsesTheValidatedDayRolloverBoundary() throws IOException {
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    String script =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                + "StarsectorMarketClockScript.java");
    assertTrue(plugin.contains("ensureMarketClockScript()"));
    assertTrue(plugin.contains("StarsectorMarketClockScript.class"));
    assertTrue(plugin.contains("observer::prepareObservation"));
    assertTrue(
        Files.notExists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                    + "RustCompanyDayObservationSourceV1.java")));
    assertFalse(script.contains("requires CoreSessionRuntime"));
    assertTrue(
        Files.notExists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                    + "StarsectorMarketClockCatchUpV1.java")));
    assertTrue(script.contains("implements EveryFrameScript"));
    assertTrue(script.contains("RustTradingAuthorityV1"));
    assertTrue(script.contains("SxbMarketAdvanceCompanyDayObservationDtoV1T"));
    assertFalse(script.contains("RustCompanyDayObservationSourceV1"));
    assertTrue(script.contains("maximumCatchUpTicksPerFrame"));
    assertTrue(script.contains("StarsectorCampaignTime.tickForCalendar("));
    assertTrue(script.contains("lastObservedCampaignDay"));
    assertTrue(script.contains("lastObservedCampaignTick"));
    assertFalse(script.contains("pollElapsed"));
    assertTrue(script.contains("POLL_INTERVAL_NANOS"));
    assertTrue(script.contains("pollDue("));
    assertTrue(script.contains("catchUpPending"));
    assertTrue(script.contains("System.nanoTime()"));
    assertTrue(script.contains("hostReady"));
    assertTrue(script.contains("SXB-DEV-CLOCK-GATE"));
    assertTrue(plugin.contains("campaignRuntimeReady()"));
    assertTrue(plugin.contains("isInNewGameAdvance()"));
    assertTrue(plugin.contains("SectorBourseModPlugin::campaignRuntimeReady"));
    assertTrue(plugin.contains("New-game runtime initialization deferred"));
    assertTrue(script.contains("authority.advanceToCampaignDay("));
    assertTrue(script.contains("authority.advanceMarketClockTo("));
    assertTrue(script.contains("afterAdvance.run()"));
    assertFalse(script.contains("StarsectorMarketClockCatchUpV1"));
    assertFalse(script.contains("closeTradingDay("));
    assertFalse(script.contains("openNextTradingDay("));
    assertFalse(script.contains("new LiquidityDayState"));
    assertTrue(plugin.contains("advanceMarketClockForUi("));
    assertTrue(plugin.contains("ensureMarketClockAlignedForUi("));
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    assertFalse(dialog.contains("setInFastAdvance("));
    assertFalse(dialog.contains("fastAdvanceBeforeWorkstation"));
  }

  @Test
  void monthlyDividendsUseNativeReportAndNeverDoublePostTheLedger() throws IOException {
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    String listener =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                + "StarsectorMonthlyDividendIncomeListenerV1.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(plugin.contains("ensureMonthlyDividendIncomeListener()"));
    assertTrue(
        plugin.contains("hasListenerOfClass(StarsectorMonthlyDividendIncomeListenerV1.class)"));
    assertTrue(listener.contains("implements EconomyTickListener"));
    // 周期监听器必须走安静查询，新生存档的合法延迟绑定窗口不能制造 AUTHORITY-NULL 事故。
    assertTrue(listener.contains("SectorBourseModPlugin.tradingRuntimeSessionIfBound()"));
    assertTrue(
        plugin.contains(
            "public static synchronized Optional<TradingRuntimeSessionV1> tradingRuntimeSessionIfBound()"));
    assertFalse(listener.contains("SectorBourseModPlugin.runtimeSession()"));
    assertFalse(listener.contains("import org.sectorbourse.bootstrap.runtime.CoreSessionRuntime;"));
    assertTrue(listener.contains("SharedData.getData().getCurrentReport()"));
    assertTrue(listener.contains("claimMonthlyReportDividendIncome("));
    assertTrue(listener.contains("authoritativeReportClaim("));
    assertFalse(listener.contains("StarsectorMonthlyDividendIncomeProjectionV1"));
    assertTrue(listener.contains("group.getChildren().clear()"));
    assertTrue(listener.contains("group.income = 0f"));
    assertTrue(listener.contains("group.upkeep = 0f"));
    assertTrue(listener.contains("replaceDividendAmounts("));
    assertFalse(listener.contains("economyIterPerMonth"));
    assertTrue(listener.contains("RefreshScheduleV1"));
    assertFalse(listener.contains("settleDividendPayment("));
    assertFalse(listener.contains("executeWalletSaga"));
    assertFalse(listener.contains("getCredits().set"));
    assertTrue(dialog.contains("sxb.ui.company.inspector.holding_title"));
    assertTrue(dialog.contains("previewMonthlyDividendForDisplay("));
    assertTrue(chinese.contains("\"sxb.ui.dividend.auto.group\""));
    assertTrue(english.contains("\"sxb.ui.dividend.auto.tooltip\""));
  }

  @Test
  void visualDialogTransparencyUsesOnlyPublicGameApi() throws IOException {
    String source =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "StarsectorVisualDialogTransparencyV1.java");

    assertFalse(source.contains("java.lang.reflect"));
    assertFalse(source.contains("setAccessible"));
    assertTrue(source.contains("dialog.setBackgroundDimAmount(0f)"));
    assertTrue(source.contains("root.setOpacity(1f)"));
  }

  @Test
  void everyNativeButtonActionHasAnExplicitOptionHandler() throws IOException {
    String source =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    Set<String> nativeActions = nativeButtonActions(source);
    Set<String> handledActions = optionActionsInMethod(source, "void handleOptionSelected");

    assertFalse(nativeActions.isEmpty());
    assertFalse(handledActions.isEmpty());
    Set<String> missing = new TreeSet<String>(nativeActions);
    missing.removeAll(handledActions);
    assertTrue(missing.isEmpty(), "Native buttons without option handlers: " + missing);
  }

  @Test
  void everyInteractiveButtonCallHasANonEmptyAction() throws IOException {
    String terminal =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String numericDialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "PlayerNumericInputDialog.java");
    Set<String> invalid = new TreeSet<String>();

    collectInvalidActionArguments(terminal, "addButton(", 1, invalid);
    collectInvalidActionArguments(terminal, "addWorkstationButton(", 2, invalid);
    collectInvalidActionArguments(terminal, "addWorkstationButtonAt(", 5, invalid);
    collectInvalidActionArguments(terminal, "addRightAlignedChartControl(", 4, invalid);
    collectInvalidActionArguments(numericDialog, "addButton(", 1, invalid);

    assertTrue(invalid.isEmpty(), "Interactive buttons without explicit actions: " + invalid);
  }

  @Test
  void buttonHostsAndNumericDialogLifecycleRemainClosed() throws IOException {
    String terminal =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String numericDialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "PlayerNumericInputDialog.java");

    assertTrue(
        methodBody(terminal, "private ButtonAPI addWorkstationButtonAt(")
            .contains("positionHitRouter.register("));
    String overlayHost =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "RetainedOverlayHostPlugin.java");
    // retained 浮层每帧只复位并复用同一个上下文，禁止重新创建 context 或回退旧绘制入口。
    assertTrue(overlayHost.contains("renderContext.resetForFrame("));
    assertTrue(overlayHost.contains("root.paint(renderContext)"));
    assertFalse(overlayHost.contains("processInput("));
    assertTrue(
        terminal.contains("setActionListenerDelegate((data, source) -> buttonPressed(data))"));
    assertTrue(
        methodBody(numericDialog, "private void build()")
            .contains("ui.setActionListenerDelegate((data, source) -> buttonPressed(data))"));
    assertTrue(
        methodBody(numericDialog, "private void build()")
            .contains("ui.setForceProcessInput(true)"));
    assertTrue(methodBody(numericDialog, "private void build()").contains("inputPlugin.focus()"));
    assertFalse(terminal.contains(".setEnabled(false)"));
    assertFalse(numericDialog.contains(".setEnabled(false)"));

    String dismissed = methodBody(numericDialog, "private void notifyDismissed()");
    assertTrue(dismissed.contains("if (dismissalNotified)"));
    assertTrue(dismissed.contains("onDismissed = null"));
    assertTrue(dismissed.contains("inputState = null"));
    assertTrue(dismissed.contains("secondInputState = null"));
    assertTrue(dismissed.contains("inputPlugin = null"));
    assertTrue(dismissed.contains("secondInputPlugin = null"));
    assertTrue(dismissed.contains("content = null"));
    assertTrue(dismissed.contains("root = null"));

    String pressed = methodBody(numericDialog, "public void buttonPressed(Object buttonId)");
    assertTrue(pressed.contains("\"confirm\".equals(buttonId)"));
    assertTrue(pressed.contains("\"cancel\".equals(buttonId)"));
  }

  @Test
  void numericInputUsesPhysicalKeyboardInsteadOfOnScreenKeypad() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String numericDialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "PlayerNumericInputDialog.java");
    String field =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TextInputFieldPluginV1.java");
    String retainedField =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingTextFieldV1.java");
    String modal =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "NumericInputModalV1.java");
    String mapper =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "StarsectorUiInputMapperV1.java");
    String overlay = methodBody(dialog, "private void rebuildNumericInputOverlay(");

    assertFalse(dialog.contains("numericInputFieldPlugin"));
    assertFalse(dialog.contains("new TextInputFieldPluginV1("));
    assertTrue(overlay.contains("new NumericInputModalV1("));
    assertTrue(overlay.contains("new UiRoot(new TradingModalScrimV1())"));
    assertTrue(overlay.contains("root.openLayer("));
    assertTrue(overlay.contains("UiLayerKindV1.MODAL"));
    assertTrue(overlay.contains("numericInputView.focusTargets()"));
    assertTrue(dialog.contains("dispatchRetainedOverlayEvent("));
    assertTrue(dialog.contains("StarsectorUiInputMapperV1.key(event)"));
    assertTrue(dialog.contains("numericInputView.text()"));
    assertTrue(modal.contains("new TradingTextFieldV1("));
    assertTrue(modal.contains("TextInputStateV1"));
    assertTrue(retainedField.contains("UiInputEventV1.KEY_BACKSPACE"));
    assertTrue(retainedField.contains("UiInputEventV1.KEY_V"));
    assertTrue(retainedField.contains("POINTER_MOVE"));
    assertTrue(retainedField.contains("event.primaryButtonDown()"));
    assertTrue(mapper.contains("Keyboard.KEY_BACK"));
    assertTrue(mapper.contains("Keyboard.KEY_V"));
    assertTrue(mapper.contains("event.getEventChar()"));
    assertTrue(mapper.contains("keyCodeToCharacter("));
    assertTrue(mapper.contains("Mouse.isButtonDown(0)"));
    assertFalse(dialog.contains(".addTextField("));
    assertFalse(numericDialog.contains(".addTextField("));
    assertFalse(dialog.contains("import com.fs.starfarer.api.ui.TextFieldAPI;"));
    assertFalse(numericDialog.contains("import com.fs.starfarer.api.ui.TextFieldAPI;"));
    assertFalse(field.contains("public void processInput("));
    assertTrue(field.contains("boolean handleInputEvent(InputEventAPI event)"));
    assertTrue(field.contains("Keyboard.KEY_V"));
    assertTrue(field.contains("Keyboard.KEY_BACK"));
    assertTrue(field.contains("moveCursorToPointer(lastPointerX)"));
    assertTrue(field.contains("!Mouse.isButtonDown(0)"));
    assertFalse(dialog.contains("handleNumericInputKeyCode("));
    assertFalse(dialog.contains("pollNumericInputKeyboard("));
    assertTrue(overlay.contains("sxb.ui.input.keyboard_hint"));
    assertFalse(overlay.contains("String[] labels"));
    assertFalse(overlay.contains("OPTION_KEYPAD_DIGIT_PREFIX"));
    assertFalse(dialog.contains("OPTION_KEYPAD_DIGIT_PREFIX"));
  }

  @Test
  void adapterNeverConstructsTheJava28UnsafeEngineTextField() throws IOException {
    try (Stream<Path> paths =
        Files.walk(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui"))) {
      List<String> offenders =
          paths
              .filter(path -> path.toString().endsWith(".java"))
              .filter(
                  path -> {
                    try {
                      String source = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
                      return source.contains(".addTextField(")
                          || source.contains("import com.fs.starfarer.api.ui.TextFieldAPI;");
                    } catch (IOException failure) {
                      throw new IllegalStateException(failure);
                    }
                  })
              .map(Path::toString)
              .collect(java.util.stream.Collectors.toList());
      assertTrue(offenders.isEmpty(), "Unsafe TextFieldAPI construction: " + offenders);
    }
  }

  @Test
  void accountPreviewKeepsTheCustomWalletActionsVisible() throws IOException {
    String terminal =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/" + "TradingWorkstationPreview.java");
    String controls =
        read("tools/ui_preview/org/sectorbourse/preview/" + "PreviewTradingControlsV1.java");
    String previewAccount =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "AccountFixtureContentV1.java");

    assertTrue(terminal.contains("OPTION_CUSTOM_DEPOSIT"));
    assertTrue(terminal.contains("OPTION_CUSTOM_WITHDRAW"));
    assertTrue(preview.contains("PreviewTradingControlsV1.drawWalletTicket("));
    assertTrue(controls.contains("new AccountInspectorViewV1("));
    assertTrue(controls.contains("AccountFixtureContentV1.walletInspector("));
    assertTrue(previewAccount.contains("\"wallet-amount-input\""));
    assertTrue(previewAccount.contains("\"wallet-deposit-submit\""));
  }

  @Test
  void holographicThemeKeepsReadableSurfacesWithoutTextureNebula() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/" + "TradingWorkstationPreview.java");

    assertFalse(dialog.contains("graphics/sector_bourse/ui/sector_bourse_nebula.jpg"));
    assertFalse(dialog.contains("tryDrawSprite("));
    assertFalse(dialog.contains("BACKDROP_TEXTURE_ALPHA"));
    assertFalse(dialog.contains("drawWorkstationRegionNebula"));
    assertFalse(dialog.contains("NebulaTextureRendererV1"));
    assertFalse(dialog.contains("WarpingSpriteRendererUtil"));
    assertFalse(dialog.contains("nebula_backdrop.png"));
    assertFalse(preview.contains("drawNebulaTextures"));
    assertFalse(preview.contains("previewNebulaTexture"));
    assertFalse(preview.contains("nebula_backdrop.png"));
    assertFalse(
        Files.exists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/resources/graphics/sector_bourse/ui/"
                    + "nebula_backdrop.png")));
    assertFalse(
        Files.exists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/render/"
                    + "NebulaTextureRendererV1.java")));
    assertTrue(dialog.contains("TradingWorkstationSurfaceV1.MARKET"));
    assertTrue(dialog.contains("TradingWorkstationSurfaceV1.CHART"));
    String surfaces = read("src/main/java/org/sectorbourse/ui/TradingWorkstationSurfaceV1.java");
    assertTrue(surfaces.contains("INFO_STRIP = 1f"));
    assertTrue(surfaces.contains("MARKET = 1f"));
    assertTrue(surfaces.contains("CHART = 1f"));
    assertFalse(surfaces.contains("BLOTTER"));
    String porthole = read("src/main/java/org/sectorbourse/ui/TradingWorkstationPortholeV1.java");
    assertTrue(porthole.contains("FRAME_BAND = 6f"));
    assertTrue(porthole.contains("breathingPhase("));
    assertFalse(porthole.contains("GLASS_TINT"));
    assertFalse(porthole.contains("GLASS_REFLECTION"));
    assertFalse(dialog.contains("SmallAsciiGlyphAtlasV1"));
    assertFalse(
        Files.exists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/render/"
                    + "SmallAsciiGlyphAtlasV1.java")));
    String renderContext =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/render/"
                + "StarsectorUiRenderContext.java");
    assertTrue(renderContext.contains("GL11.glPushAttrib(SPRITE_STATE_MASK)"));
    assertTrue(renderContext.contains("restoreTextureWindow("));
    assertTrue(renderContext.contains("GL11.glPopAttrib()"));
    assertTrue(dialog.contains("float actualHeight = Math.abs(openY - closeY);"));
    assertTrue(dialog.contains("float bodyHeight = Math.max(3f, actualHeight);"));
    assertTrue(dialog.contains("(openY + closeY) * 0.5f - bodyHeight * 0.5f"));
    assertTrue(dialog.contains("new CompanyRailViewV1("));
    assertTrue(
        read("src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "CompanyRailViewV1.java")
            .contains("new TradingTextFieldV1("));
    assertFalse(dialog.contains("new TextInputFieldPluginV1("));
    assertTrue(dialog.contains("new NumericInputModalV1("));
    assertTrue(
        read("src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "NumericInputModalV1.java")
            .contains("new TradingTextFieldV1("));
    assertFalse(dialog.contains(".addTextField("));
    assertFalse(dialog.contains("import com.fs.starfarer.api.ui.TextFieldAPI;"));
    assertTrue(dialog.contains("updateHoveredWorkstationRegion()"));
    assertTrue(dialog.contains("drawHoveredPanelAccents("));
    assertTrue(dialog.contains("workstationLayout == null || id == null"));
    assertTrue(dialog.contains("drawWorkstationChassis("));
    assertTrue(dialog.contains("WORKSTATION_SHELL_CHASSIS"));
  }

  @Test
  void liveRuntimeExceptionsKeepCompactNativeReason() throws IOException {
    String source =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "LiveRuntimeClientException.java");

    assertTrue(source.contains("super(message, cause);"));
    assertTrue(source.contains("message.append(':').append(nativeStatus.trim());"));
    assertTrue(source.contains("message.append(':').append(diagnostic.trim());"));
    assertTrue(source.contains("return errorContract.isRecoverableCommandFailure();"));
    assertFalse(source.contains("case \"SXB-LIVE-INSUFFICIENT-MARGIN\":"));
  }

  @Test
  void gameDayOpenSourceUsesObservedEconomyAndExactLaneSet() throws IOException {
    String source =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                + "StarsectorMarketDayOpenSource.java");
    String bootstrap =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/"
                + "StarsectorFreshSessionBootstrap.java");
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");

    assertTrue(source.contains("implements MarketDayOpenSourceV1"));
    assertTrue(source.contains("StarsectorEconomyObserver"));
    assertTrue(source.contains("StarsectorEconomyCompanyProjectionAdapterV1"));
    assertFalse(source.contains("ProjectionPortV1"));
    assertFalse(source.contains("EconomyCompanyProjectionService"));
    assertTrue(source.contains("CompanyCatalogIdentityModeV1.catalogMarketSet"));
    assertTrue(source.contains("CompanyCatalogV1 activeCatalog"));
    // 市场日来源同样逐日读取 canonical 目录，避免目录同步或新档延迟 bootstrap 后保留旧快照。
    assertTrue(source.contains("Supplier<CompanyCatalogV1> companyCatalogLoader"));
    assertTrue(source.contains("companyCatalogLoader.get()"));
    assertFalse(source.contains("this.companyCatalog = CompanyCatalogSettings.loadCanonical()"));
    assertTrue(source.contains("StarsectorNpcEquityBootstrapClientV1"));
    assertTrue(source.contains("currentInstrumentIds"));
    assertTrue(source.contains("campaignStartConfiguration"));
    assertTrue(source.contains("bootstrapClient"));
    assertFalse(source.contains("Collections.sort"));
    assertFalse(source.contains("Comparator"));
    assertTrue(source.contains("new RawDayOpenPlanV1("));
    assertFalse(source.contains("new MarketDayOpenBundleV1("));
    assertFalse(source.contains("CoreSessionRuntimeBootstrapFactory"));
    assertFalse(source.contains("openInitialDay("));
    assertFalse(source.contains("nextDayMarket("));
    assertFalse(source.contains("frozenHaltedMarket("));
    assertFalse(source.contains("participantOpenPriceMoveRawBps("));
    assertFalse(source.contains("effectiveSpreadBps("));
    assertFalse(source.contains("frozenStatusFor("));
    assertFalse(source.contains("new LiquiditySnapshot("));
    assertTrue(bootstrap.contains("new StarsectorMarketDayOpenSource("));
    assertTrue(bootstrap.contains("bootstrapPlan.bootstrapMarkets()"));
    assertTrue(bootstrap.contains("fallback.bootstrapMarkets()"));
    assertFalse(bootstrap.contains("Collections.sort"));
    assertFalse(bootstrap.contains("selectBootstrapMarkets"));
    assertFalse(bootstrap.contains("Comparator"));
    assertTrue(plugin.contains("new StarsectorMarketDayOpenSource("));
    String restore = methodBody(plugin, "private void restoreRuntimeSession(");
    assertTrue(restore.contains("persistence.restoreIfPresent()"));
    assertTrue(restore.contains("persistence.bootstrap(freshPlan.request())"));
    assertTrue(restore.contains("restoredClient"));
    assertTrue(restore.contains("frozenConfigurationSnapshot"));
    assertTrue(restore.contains("readCampaignStartConfigurationSnapshot("));
    assertFalse(restore.contains(".readCommittedHostView("));
    assertTrue(restore.contains("StarsectorCampaignStartSettings.decodeFrozen("));
    assertTrue(restore.contains("RustTradingAuthorityV1.fromLiveRuntimeClient("));
    assertTrue(restore.contains("pendingRestoredClient"));
    assertTrue(restore.contains("closePendingRestoredClient(pendingRestoredClient)"));
    assertTrue(restore.contains("session.companyCatalogCache.clearRuntimeCatalog()"));
    assertTrue(plugin.contains("session.companyCatalogCache.clearRuntimeCatalog()"));
    assertFalse(restore.contains("CoreSessionRuntimePersistenceCoordinator.runtimeGeneration("));
  }

  @Test
  void bothSupportedLocalesExposeTheTerminalEntryAndOrderCopy() throws IOException {
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(english.contains("\"sxb.ui.readonly.banner\""));
    assertTrue(english.contains("\"sxb.ui.readonly.close\""));
    // 任一目录缺少键都会让交易命令在游戏中显示为原始标识符；终端新增玩家可见动作时必须同步两种语言。
    assertTrue(english.contains("\"sxb.ui.order.buy_one\""));
    assertTrue(english.contains("\"sxb.ui.order.cancel\""));
    assertTrue(chinese.contains("\"sxb.ui.readonly.banner\""));
    assertTrue(chinese.contains("\"sxb.ui.readonly.close\""));
    assertTrue(chinese.contains("\"sxb.ui.order.buy_one\""));
    assertTrue(chinese.contains("\"sxb.ui.order.cancel\""));
    assertTrue(english.contains("\"sxb.ui.workstation.session_range\""));
    assertTrue(chinese.contains("\"sxb.ui.workstation.session_range\""));
  }

  @Test
  void previewRunsFinalCompositeContrastGateBeforeRendering() throws IOException {
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String navigation =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingNavigationViewV1.java");
    String header =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingWorkstationHeaderViewV1.java");
    String field =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingTextFieldV1.java");
    String chromeAdapter =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewWorkstationChromeAdapterV1.java");
    String gate = methodBody(preview, "private static void verifyContrastGate(");

    assertTrue(preview.contains("verifyContrastGate();"));
    assertTrue(gate.contains("TradingWorkstationContrastV1.audit()"));
    assertTrue(gate.contains("System.out.println(audit.summary());"));
    assertTrue(gate.contains("if (!audit.passed())"));
    assertTrue(gate.contains("throw new IllegalStateException("));
    assertFalse(preview.contains("TradingWorkstationSurfaceV1.panelTopAlpha(alpha)"));
    assertFalse(preview.contains("TradingWorkstationSurfaceV1.headerTopAlpha(alpha)"));
    assertTrue(chromeAdapter.contains("TradingWorkstationPaletteV1.PANEL"));
    assertTrue(chromeAdapter.contains("TradingWorkstationPaletteV1.PANEL_ALTERNATE"));
    assertTrue(chromeAdapter.contains("TradingWorkstationPaletteV1.CHART"));
    assertTrue(chromeAdapter.contains("TradingWorkstationChromeV1.SHELL_LARGE_CUT"));
    assertTrue(navigation.contains("TradingWorkstationSurfaceV1.HEADER_STATUS_BED"));
    assertTrue(navigation.contains("context.theme().colors().surface()"));
    assertFalse(header.contains("HEADER_TEXT_BED"));
    assertFalse(header.contains("paintTextBed("));
    assertTrue(field.contains("UiRoundedGlassPaintV1.fillRecessedControl("));
    assertTrue(field.contains("state.focused() ? colors.focus() : colors.border()"));
  }

  @Test
  void staleInspectorKeepsReadOnlyContentWithoutActionRoute() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String ticket = methodBody(dialog, "private void buildWorkstationTicket(");
    String stale = methodBody(dialog, "private ReadOnlyDataContentV1 staleInspectorContent(");
    String clearInspector = methodBody(dialog, "private void clearTradingInspectorView(");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String previewReadOnly =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewReadOnlyDataV1.java");
    String scene =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "TradingWorkstationProductionSceneV1.java");
    String fixture =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/framework/"
                + "StaleInspectorFixtureContentV1.java");
    String diagnostics =
        methodBody(dialog, "private ReadOnlyDataContentV1 diagnosticsMainContent(");

    assertTrue(
        ticket.contains("Optional<CommittedSnapshotV1> displayed = session.displaySnapshot();"));
    assertTrue(ticket.contains("if (session.isRuntimeViewStale())"));
    assertTrue(ticket.contains("buildStaleInspectorView("));
    assertTrue(clearInspector.contains("workstationInspectorPortholeBounds = UiRect.EMPTY;"));
    assertTrue(stale.contains("sxb.ui.runtime.stale_short"));
    assertFalse(stale.contains("lastRuntimeFailureCode"));
    assertFalse(stale.contains("SXB-"));
    assertTrue(stale.contains("sxb.ui.runtime.account"));
    assertTrue(stale.contains("sxb.ui.runtime.active_orders"));
    assertTrue(diagnostics.contains("lastRuntimeFailureCode"));
    assertFalse(stale.contains("OPTION_"));
    assertFalse(stale.contains("addWorkstationButton"));
    assertFalse(stale.contains("commandProvider"));
    assertFalse(stale.contains("previewMarginLong"));
    assertTrue(preview.contains("PreviewReadOnlyDataV1.drawStaleInspector("));
    assertTrue(previewReadOnly.contains("StaleInspectorFixtureContentV1.create("));
    assertFalse(
        previewReadOnly.contains("private static ReadOnlyDataContentV1 staleInspectorContent("));
    assertTrue(scene.contains("\"trading.stale.inspector\""));
    assertTrue(scene.contains("StaleInspectorFixtureContentV1.create("));
    assertTrue(fixture.contains("数据暂不可用 / 已暂停交易"));
    assertTrue(fixture.contains("持仓  100  持仓均价 1326.00"));
  }

  @Test
  void campaignListenerHasSingleInstanceLifecycleAndJournalWiring() throws IOException {
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    String listener =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorCampaignEventJournalListenerV1.java");
    String lifecycle =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorCampaignEventListenerLifecycleV1.java");
    String adapter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorPublicMarketSignalAdapter.java");

    assertTrue(listener.contains("super(false)"));
    assertTrue(listener.contains("private transient StarsectorCampaignEventJournalV1 journal"));
    assertTrue(listener.contains("listener.player_market_transaction"));
    assertTrue(lifecycle.contains("sector.getAllListeners()"));
    assertTrue(lifecycle.contains("RegistrationResultV1.REPAIRED"));
    assertTrue(plugin.contains("resetCampaignEventJournalBinding();"));
    assertTrue(plugin.contains("StarsectorCampaignEventListenerLifecycleV1.ensureRegistered("));
    assertTrue(
        plugin.contains("new StarsectorPublicMarketSignalAdapter(session.campaignEventJournal)"));
    assertTrue(adapter.contains("campaignEventJournal.observationsForSignal(gameDay)"));
    assertTrue(adapter.contains("LiveOperation.ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS"));
    assertFalse(adapter.contains("ProductionPublicSignalPortV1"));
    assertTrue(
        Files.notExists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                    + "ProductionPublicSignalPortV1.java")));
    assertTrue(
        Files.notExists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                    + "StarsectorProductionPublicSignalPortV1.java")));
  }

  @Test
  void campaignRuntimeStateIsOwnedByTransientPerSectorSession() throws IOException {
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");
    String session =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "StarsectorCampaignSessionV1.java");

    assertTrue(plugin.contains("private StarsectorCampaignSessionV1 activeSession;"));
    assertTrue(plugin.contains("manager.getListeners(StarsectorCampaignSessionV1.class)"));
    assertTrue(plugin.contains("manager.addListener(created, true);"));
    assertTrue(plugin.contains("closeAndDetachCampaignSession(previous);"));
    assertTrue(plugin.contains("session != null && !session.closed && session.sector == sector"));
    assertTrue(session.contains("boolean closed;"));
    assertTrue(session.contains("this.campaignSessionId = diagnostics.campaignSessionId();"));
    assertFalse(plugin.contains("private static volatile"));
    assertFalse(plugin.contains("activePlugin"));
    assertFalse(plugin.contains("beginCampaignSession()"));
    assertFalse(session.contains("static volatile"));
  }

  @Test
  void campaignPublicEventsUseRustCommittedFactsInsteadOfJavaRingStorage() throws IOException {
    String signalAdapter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorPublicMarketSignalAdapter.java");
    String client =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                + "LiveRuntimeDomainAdapterV1.java");
    String journal =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorCampaignEventJournalV1.java");
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/"
                + "SectorBourseModPlugin.java");

    assertTrue(client.contains("LiveOperation.RECORD_PUBLIC_EVENT"));
    assertTrue(client.contains("LiveOperation.READ_PENDING_PUBLIC_EVENTS"));
    assertTrue(signalAdapter.contains("LiveOperation.ASSEMBLE_PRODUCTION_PUBLIC_MARKET_SIGNALS"));
    assertTrue(journal.contains("port.record("));
    assertTrue(journal.contains("port.readPending(currentDay)"));
    assertFalse(journal.contains("ArrayDeque"));
    assertFalse(journal.contains("DEFAULT_CAPACITY"));
    assertTrue(
        plugin.contains(
            "new StarsectorCampaignEventJournalV1(SectorBourseModPlugin::currentTradingAuthority)"));
    assertFalse(plugin.contains("journalCapacity"));
  }

  @Test
  void companyFinancialsUseMarketCapScaleAndFrozenShares() throws IOException {
    String plugin =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String financialProjection =
        read("rust/crates/sxb-application/src/company_financial_projection.rs");
    String financialReadView =
        read(
            "src/main/java/org/sectorbourse/contracts/runtime/"
                + "CompanyFinancialProjectionReadViewV1.java");
    String english = read("src/main/resources/data/config/sector_bourse/i18n/en-US/ui.json");
    String chinese = read("src/main/resources/data/config/sector_bourse/i18n/zh-Hans/ui.json");

    assertTrue(plugin.contains("companyFinancialProjectionForInstrument("));
    assertTrue(plugin.contains("classificationHash"));
    assertTrue(plugin.contains("runtime.companyValuation(query)"));
    assertTrue(plugin.contains("valuation.get().financial()"));
    assertFalse(plugin.contains("CompanyFinancialProjectionV1"));
    assertTrue(plugin.contains("SectorBourseModPlugin.campaignBootstrapSharesOutstandingUnits()"));
    assertFalse(plugin.contains("company.assetProxy()"));
    assertFalse(plugin.contains("company.economicFlowProxy()"));
    assertFalse(plugin.contains("IndustryDisruptionValuationServiceV1"));
    assertTrue(plugin.contains("StarsectorIndustryDisruptionValuationPortV1"));
    assertTrue(plugin.contains("projectForCompanies("));
    assertTrue(plugin.contains("batch, economy.classification()"));
    // 新财务仪表盘在风险块中保留“剩余扰动损失”和设施覆盖摘要；旧的三列表格已删除，
    // 不再要求源码继续保留已无生产消费方的分期限情景键。
    assertTrue(plugin.contains("sxb.ui.company.disruption_remaining"));
    assertTrue(plugin.contains("sxb.ui.company.disruption_facilities"));
    assertTrue(plugin.contains("sxb.ui.company.total_shares"));
    assertTrue(plugin.contains("sxb.ui.company.player_holding"));
    assertTrue(plugin.contains("sxb.ui.company.market_cap"));
    assertTrue(plugin.contains("sxb.ui.company.ownership_model_note"));
    assertTrue(financialProjection.contains("company_financial_projection("));
    assertTrue(financialProjection.contains("MONTHLY_REVENUE_TO_MARKET_CAP_PPM"));
    assertTrue(financialProjection.contains("ASSET_BASE_TO_MARKET_CAP_PPM"));
    assertTrue(financialProjection.contains("market_cap_minor_units("));
    assertTrue(financialReadView.contains("CompanyFinancialProjectionReadViewV1"));
    assertFalse(financialReadView.contains("BigInteger"));
    assertTrue(english.contains("\"sxb.ui.company.financials_title\""));
    assertTrue(chinese.contains("\"sxb.ui.company.financials_title\""));
    assertTrue(english.contains("\"sxb.ui.company.market_cap\""));
    assertTrue(chinese.contains("\"sxb.ui.company.market_cap\""));
    assertTrue(english.contains("\"sxb.ui.company.ownership_model_note\""));
    assertTrue(chinese.contains("\"sxb.ui.company.ownership_model_note\""));
    assertTrue(english.contains("\"sxb.ui.company.disruption_one_day\""));
    assertTrue(chinese.contains("\"sxb.ui.company.disruption_one_day\""));
  }

  private static boolean containsStarsectorImport(Path path) {
    try {
      String source = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
      return source.contains("import com.fs.starfarer");
    } catch (IOException exception) {
      throw new IllegalStateException("Unable to read " + path, exception);
    }
  }

  private static Set<String> nativeButtonActions(String source) {
    Set<String> actions = new TreeSet<String>();
    collectCallActions(source, "addButton(", actions);
    collectCallActions(source, "addWorkstationButton(", actions);
    collectCallActions(source, "addWorkstationButtonAt(", actions);
    collectCallActions(source, "addRightAlignedChartControl(", actions);
    return actions;
  }

  private static void collectInvalidActionArguments(
      String source, String marker, int actionArgumentIndex, Set<String> invalid) {
    int from = 0;
    while (true) {
      int markerIndex = source.indexOf(marker, from);
      if (markerIndex < 0) {
        return;
      }
      int open = markerIndex + marker.length() - 1;
      int close = matchingDelimiter(source, open, '(', ')');
      if (close < 0) {
        return;
      }
      if (!isMethodDeclaration(source, markerIndex)) {
        List<String> arguments = topLevelArguments(source.substring(open + 1, close));
        if (actionArgumentIndex >= arguments.size()) {
          invalid.add(marker + " missing action argument");
        } else {
          String action = arguments.get(actionArgumentIndex).trim();
          if (action.isEmpty()
              || "null".equals(action)
              || "\"\"".equals(action)
              || !hasExplicitActionToken(action)) {
            invalid.add(marker + arguments);
          }
        }
      }
      from = close + 1;
    }
  }

  private static boolean isMethodDeclaration(String source, int markerIndex) {
    int lineStart = source.lastIndexOf('\n', markerIndex) + 1;
    String line = source.substring(lineStart, markerIndex).trim();
    return line.startsWith("private ")
        || line.startsWith("protected ")
        || line.startsWith("public ")
        || line.matches(
            "(?:abstract\\s+)?(?:static\\s+)?(?:final\\s+)?[A-Za-z_][A-Za-z0-9_<>, ?.\\[\\]]*");
  }

  private static boolean hasExplicitActionToken(String action) {
    // 三个按钮宿主把调用方提供的 actionId 原样转交给原生 ButtonAPI；其调用点仍由
    // collectInvalidActionArguments() 逐项检查。sellAllOption 是本类构造的动态选项令牌。
    return action.contains("OPTION_")
        || action.startsWith("\"")
        || "actionId".equals(action)
        || "sellAllOption".equals(action);
  }

  private static List<String> topLevelArguments(String source) {
    List<String> arguments = new ArrayList<String>();
    int start = 0;
    int parentheses = 0;
    int braces = 0;
    int brackets = 0;
    boolean string = false;
    boolean character = false;
    boolean escaped = false;
    for (int index = 0; index < source.length(); index++) {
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
      if (current == '(') {
        parentheses++;
      } else if (current == ')') {
        parentheses--;
      } else if (current == '{') {
        braces++;
      } else if (current == '}') {
        braces--;
      } else if (current == '[') {
        brackets++;
      } else if (current == ']') {
        brackets--;
      } else if (current == ',' && parentheses == 0 && braces == 0 && brackets == 0) {
        arguments.add(source.substring(start, index).trim());
        start = index + 1;
      }
    }
    arguments.add(source.substring(start).trim());
    return arguments;
  }

  @Test
  void runtimeAndPreviewShareWindowChromeNestedClipsAndFontSizingContract() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String renderer =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/render/"
                + "StarsectorUiRenderContext.java");
    String previewRenderer =
        read("tools/ui_preview/org/sectorbourse/preview/Java2DUiRenderContext.java");
    String chromeAdapter =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewWorkstationChromeAdapterV1.java");
    String previewPorthole =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewPortholeEnvironmentV1.java");
    String renderBelow = methodBody(dialog, "private void renderBelowFrame(");
    String shell = methodBody(preview, "private static void renderShell(");
    String panelOutline = methodBody(dialog, "private void drawWorkstationPanelOutline(");

    assertTrue(dialog.contains("TradingWorkstationLayoutV1.centeredWindow("));
    assertTrue(preview.contains("TradingWorkstationLayoutV1.resolve("));
    assertFalse(preview.contains("proportional-preview master=1920x1080"));
    assertFalse(preview.contains("SCREEN_INSET_RATIO"));
    assertTrue(renderBelow.contains("drawWorkstationChassis("));
    assertTrue(renderBelow.contains("drawWorkstationPanelOutline("));
    assertTrue(!panelOutline.isEmpty());
    assertTrue(dialog.contains("TradingWorkstationSurfaceV1.panelTopAlpha(alpha)"));
    assertTrue(dialog.contains("TradingWorkstationSurfaceV1.PANEL_BOTTOM_FACTOR"));
    assertTrue(dialog.contains("drawArmorPanel("));
    assertTrue(dialog.contains("WORKSTATION_HEADER_CARD"));
    assertTrue(dialog.contains("TradingWorkstationChromeV1.SHELL_LARGE_CUT"));
    assertTrue(dialog.contains("WORKSTATION_ARMOR_LIGHT"));
    assertTrue(dialog.contains("hoveredWorkstationRegion == WorkstationRegionId.HEADER"));
    assertFalse(dialog.contains("hovered ? 0.70f : 0.34f"));
    String roundedShape = methodBody(dialog, "private static void drawRoundedScreenShape(");
    assertTrue(roundedShape.contains("if (fill)"));
    assertTrue(roundedShape.contains("GL_TRIANGLE_FAN"));
    assertTrue(roundedShape.contains("emitRoundedContour("));
    assertTrue(roundedShape.contains("emitRoundedContourStart("));
    String scratchPolygonFill = methodBody(dialog, "private static void drawScratchPolygonFill(");
    assertTrue(scratchPolygonFill.contains("GL11.glVertex2f(polygon[0], polygon[1])"));
    String scratchGradientFill = methodBody(dialog, "private void drawScratchPolygonGradientFill(");
    assertTrue(
        scratchGradientFill.lastIndexOf("armorPolygonScratch[0]")
            > scratchGradientFill.lastIndexOf("for (int index"));
    String roundedContour = methodBody(dialog, "private static void emitRoundedContour(");
    assertTrue(roundedContour.contains("emitRoundedContourStart(left, top, bottom, radius,"));
    assertTrue(shell.contains("if (decorations && hoverChart)"));
    assertTrue(
        preview.contains(
            "PreviewWorkstationChromeAdapterV1.fillWindowBackground(graphics, layout)"));
    assertTrue(dialog.contains("GL11.glScissor("));
    assertFalse(preview.contains("TradingWorkstationPortholeV1.glassTintAlpha("));
    assertFalse(preview.contains("fillRoundedPanel(graphics, color, bounds"));
    assertTrue(chromeAdapter.contains("static void panel("));
    assertTrue(chromeAdapter.contains("g.setColor(LINE)"));
    assertFalse(chromeAdapter.contains("drawString("));
    assertTrue(previewPorthole.contains("settings.reinforcedFrame()"));
    assertTrue(previewPorthole.contains("paintObservationAids("));
    assertFalse(previewPorthole.contains("writeGlassReflectionGlints("));
    assertTrue(renderer.contains("disable2dRasterObstructions();"));
    assertTrue(renderer.contains("GL11.glDisable(GL11.GL_POLYGON_SMOOTH);"));
    assertTrue(renderer.contains("emitChamferContourStart("));
    assertTrue(renderer.contains("emitRoundedContourStart("));
    String chamferFill = methodBody(renderer, "private void drawChamferedGeometry(");
    assertTrue(
        chamferFill.indexOf("emitChamferContourStart(")
            > chamferFill.indexOf("emitChamferContour("),
        "chamfer triangle fan must repeat its first contour vertex before glEnd");
    assertTrue(
        chamferFill.contains("drawAntiAliasedChamferFill("),
        "solid chamfer surfaces must use coverage-band antialiasing instead of hard fill plus halo");
    String coverage =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/render/"
                + "StarsectorChamferCoverageV1.java");
    assertTrue(coverage.contains("GL11.GL_QUADS"));
    assertTrue(coverage.contains("GL11.glColor4f("));
    String roundedFill = methodBody(renderer, "private void drawRoundedGeometry(");
    assertTrue(
        roundedFill.indexOf("emitRoundedContourStart(")
            > roundedFill.indexOf("emitRoundedContour("),
        "rounded triangle fan must repeat its first contour vertex before glEnd");
    assertTrue(
        roundedFill.contains("drawAntiAliasedRoundedFill("),
        "solid rounded surfaces must use paired outer/inner coverage contours");
    String roundedCoverage = methodBody(renderer, "private boolean drawAntiAliasedRoundedFill(");
    assertTrue(roundedCoverage.contains("GL11.GL_TRIANGLE_STRIP"));
    assertTrue(roundedCoverage.contains("emitRoundedFeatherArc("));
    assertTrue(renderer.contains("clips.peekLast()"));
    assertTrue(renderer.contains(".intersection(requested)"));
    String applyClip = methodBody(renderer, "private void applyClip(");
    assertTrue(applyClip.contains("applyScissor(0, 0, 0, 0)"));
    assertTrue(renderer.contains("GL11.glScissor(x, y, width, height)"));
    String drawText = methodBody(renderer, "public void drawText(");
    assertTrue(drawText.contains("font.drawLine(this, text, bounds, argb, opacity, alignment)"));
    assertFalse(drawText.contains("color(argb)"));
    String pushClip = methodBody(renderer, "public void pushClip(");
    String popClip = methodBody(renderer, "public void popClip(");
    String setColor = methodBody(renderer, "private void setColor(");
    assertTrue(pushClip.contains("boolean outermost = clips.isEmpty()"));
    assertTrue(pushClip.contains("if (outermost)"));
    assertEquals(1, countOccurrences(pushClip, "GL11.glPushAttrib("));
    assertTrue(popClip.contains("if (clips.isEmpty())"));
    assertEquals(1, countOccurrences(popClip, "GL11.glPopAttrib()"));
    assertTrue(popClip.contains("applyClip(clips.peekLast())"));
    assertEquals(1, countOccurrences(renderer, ".getScreenScaleMult()"));
    assertTrue(setColor.contains("(argb >>> 24)"));
    assertFalse(setColor.contains("new Color"));
    assertTrue(previewRenderer.contains("graphics.setClip(0, 0, 0, 0)"));
    assertTrue(previewRenderer.contains("UiLogicalFontV1.resolve(fontKey)"));
    assertTrue(previewRenderer.contains("visualBounds.getHeight()"));
    assertTrue(previewRenderer.contains("desiredVisualTop"));
    assertFalse(previewRenderer.contains("bounds.height() - metrics.getHeight()"));
    assertTrue(previewRenderer.contains("theme = UiTheme.defaults();"));
    assertFalse(previewRenderer.contains("previewTheme("));
    assertFalse(previewRenderer.contains("typography.bodySize() + 1"));
  }

  @Test
  void retainedUiNeverUsesUnsupportedImmediateDisplayLists() throws IOException {
    String runtime =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalWorkstationStateV1.java");

    assertFalse(runtime.contains("glGenLists("));
    assertFalse(runtime.contains("glNewList("));
    assertFalse(runtime.contains("glCallList("));
    assertFalse(runtime.contains("glDeleteLists("));
    String paint = methodBody(runtime, "void paintRetainedRoot(");
    assertTrue(paint.contains("root.flushInvalidation()"));
    assertTrue(paint.contains("root.paint(context)"));
  }

  @Test
  void previewAndRuntimeContainNoAsciiGlitchLayers() throws IOException {
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");

    assertFalse(preview.contains("AsciiGlitchPatternV1"));
    assertFalse(preview.contains("drawAsciiGlitch"));
    assertFalse(preview.contains("drawAsciiMicroGlitch"));
    assertFalse(dialog.contains("AsciiGlitchPatternV1"));
    assertFalse(dialog.contains("drawAsciiGlitch"));
    assertFalse(dialog.contains("drawWorkstationChrome("));
  }

  @Test
  void panelHoverAccentsUseSharedAngularSegmentsWithoutArcs() throws IOException {
    String preview =
        read("tools/ui_preview/org/sectorbourse/preview/TradingWorkstationPreview.java");
    String chromeAdapter =
        read("tools/ui_preview/org/sectorbourse/preview/PreviewWorkstationChromeAdapterV1.java");
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String previewAccents = methodBody(chromeAdapter, "private static void drawHoverAccents(");
    if (previewAccents.isEmpty()) {
      previewAccents = methodBody(chromeAdapter, "static void drawHoverAccents(");
    }
    String runtimeAccentSource = methodBody(dialog, "private void drawWorkstationHoverAccents(");
    String runtimeAccents = methodBody(dialog, "private void drawHoveredPanelAccents(");

    assertTrue(previewAccents.contains("TradingWorkstationChromeV1.hoverAccentSegments("));
    assertTrue(preview.contains("PreviewWorkstationChromeAdapterV1.drawHoverAccents("));
    assertTrue(runtimeAccentSource.contains("TradingWorkstationChromeV1.hoverAccentSegments("));
    assertFalse(previewAccents.contains("drawArc"));
    assertFalse(runtimeAccents.contains("Math.cos"));
    assertFalse(runtimeAccents.contains("Math.sin"));
  }

  @Test
  void accountAndOrderTablesKeepAllRowsAndAccountShowsTotalUnrealizedPnl() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String orders = methodBody(dialog, "private ReadOnlyDataContentV1 ordersPageContent(");
    String account = methodBody(dialog, "private ReadOnlyDataContentV1 accountPageContent(");
    String positionRows =
        methodBody(dialog, "private List<ReadOnlyDataContentV1.RowV1> accountPositionRows(");
    String tone =
        methodBody(dialog, "private static ReadOnlyDataContentV1.ToneV1 accountUnrealizedPnlTone(");
    String summaryText = methodBody(dialog, "private String accountUnrealizedPnlSummaryText(");
    String preview = read("tools/ui_preview/org/sectorbourse/preview/PreviewReadOnlyDataV1.java");

    assertFalse(orders.contains("visibleOrderLimit"));
    assertFalse(orders.contains("sxb.ui.risk.more"));
    assertTrue(orders.contains("List<OrderReadViewV1> visible = filtered"));
    assertTrue(orders.contains("ReadOnlyDataContentV1.cards("));
    assertFalse(account.contains("visibleMarketLimit"));
    assertFalse(account.contains("sxb.ui.risk.more"));
    String dashboard = methodBody(dialog, "AccountDashboardContentV1 accountDashboardContent(");
    assertTrue(dashboard.contains("accountUnrealizedPnlSummary(snapshot)"));
    assertTrue(dashboard.contains("accountDashboardPositionRows("));
    assertTrue(dashboard.contains("accountDashboardActivityContent("));
    assertTrue(summaryText.contains("sxb.ui.account.unrealized_pl"));
    assertTrue(summaryText.contains("summary.returnPercentText()"));
    assertFalse(positionRows.contains("rows.size() >= limit"));
    String dashboardPositionRows =
        methodBody(
            dialog, "List<AccountDashboardContentV1.PositionRowV1> accountDashboardPositionRows(");
    assertTrue(dashboardPositionRows.contains("summary.positions()"));
    assertTrue(tone.contains("ReadOnlyDataContentV1.ToneV1.POSITIVE"));
    assertTrue(tone.contains("ReadOnlyDataContentV1.ToneV1.NEGATIVE"));
    assertTrue(tone.contains("ReadOnlyDataContentV1.ToneV1.MUTED"));
    assertTrue(preview.contains("AccountFixtureContentV1.dashboard("));
  }

  @Test
  void retainedBitmapFontBatchesGlyphsPerLineInsteadOfPerGlyphStateChanges() throws IOException {
    String font =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/render/"
                + "StarsectorBitmapFontV1.java");
    String context =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/render/"
                + "StarsectorUiRenderContext.java");
    String drawLine = methodBody(font, "public void drawLine(");
    // 五参数兼容重载只做转发，真正的批绘逻辑位于带 textureScale 的六参数重载；
    // 继续按首个同名方法截取会把转发函数误判成缺少纹理绑定实现。
    String batch = methodBody(context, "float textureScale) {");

    assertTrue(font.contains("private float[] regionScratch"));
    assertTrue(font.contains("private final int[] glyphCodePoints"));
    assertTrue(font.contains("private final GlyphV1[] glyphBySlot"));
    assertFalse(font.contains("private final Map<Integer, GlyphV1> glyphs"));
    assertFalse(methodBody(font, "public boolean supportsText(").contains("Integer.valueOf("));
    assertFalse(methodBody(font, "public float measureWidth(").contains("Integer.valueOf("));
    assertFalse(methodBody(font, "private GlyphV1 findGlyph(").contains("Integer.valueOf("));
    assertTrue(drawLine.contains("regionScratch[regionOffset + 7] = textureHeight"));
    assertFalse(drawLine.contains("Integer.valueOf("));
    assertTrue(drawLine.contains("context.drawSpriteRegionsAtHost("));
    assertTrue(
        drawLine.contains("regionScratch, regionCount, argb, opacity, renderScale"),
        "bitmap glyph batching must pass logical renderScale into texture filtering");
    assertFalse(drawLine.contains("drawSpriteRegionAtHost("));
    assertTrue(batch.contains("sprite.bindTexture()"));
    assertTrue(batch.contains("GL11.glBegin(GL11.GL_QUADS)"));
    assertTrue(batch.contains("GL11.glTexCoord2f(textureX, textureY)"));
    assertTrue(batch.contains("for (int index = 0; index < regionCount; index++)"));
    assertTrue(batch.contains("(tintArgb >>> 24)"));
    assertTrue(
        batch.contains("fontTextureFilter(contentScale * safeTextureScale)"),
        "worker scale and logical glyph scale must both participate in filter selection");
    assertFalse(batch.contains("new Color"));
  }

  @Test
  void retainedShellHotPathAvoidsPerFrameCollectionsAndColorObjects() throws IOException {
    String dialog =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/ui/"
                + "TradingTerminalDialogPlugin.java");
    String renderBelow = methodBody(dialog, "private void renderBelowFrame(");
    String porthole = methodBody(dialog, "private void drawWorkstationPortholeFrame(");
    String chassis = methodBody(dialog, "private void drawWorkstationChassis(");
    String armor = methodBody(dialog, "private void drawArmorPanel(");
    String pointerRelease =
        methodBody(dialog, "private void releaseStaleRetainedPointerCaptures()");
    String hover = methodBody(dialog, "private void updateHoveredWorkstationRegion()");
    String hoverAccent = methodBody(dialog, "private void drawWorkstationHoverAccents(");
    String hoverPaint = methodBody(dialog, "private void drawHoveredPanelAccents(");

    assertFalse(renderBelow.contains("new Color("));
    assertFalse(renderBelow.contains("singletonList("));
    assertFalse(porthole.contains("new Color("));
    assertFalse(chassis.contains("new Color("));
    assertFalse(chassis.contains("new float["));
    assertFalse(armor.contains("new Color("));
    assertFalse(armor.contains("new float["));
    assertTrue(chassis.contains("fillChassisOutsideHoles("));
    assertTrue(dialog.contains("GL11.glScissor("));
    assertFalse(pointerRelease.contains("new UiRoot["));
    assertFalse(hover.contains("WorkstationRegionId[]"));
    assertTrue(hoverAccent.contains("hoverAccentRegion != hoveredWorkstationRegion"));
    assertFalse(hoverPaint.contains("hoverAccentSegments("));
  }

  private static void assertNoLegacyCompanyCatalogMigrationPath(Path root) throws IOException {
    List<Path> sources = new ArrayList<Path>();
    try (Stream<Path> paths = Files.walk(root)) {
      paths.filter(path -> path.toString().endsWith(".java")).forEach(sources::add);
    }
    for (Path sourcePath : sources) {
      String source = new String(Files.readAllBytes(sourcePath), StandardCharsets.UTF_8);
      assertFalse(
          source.contains("CompanyCatalogIdentityMigrationTransactionV1"), sourcePath.toString());
      assertFalse(source.contains("CompanyCatalogMigrationUiLogic"), sourcePath.toString());
      assertFalse(source.contains("applyWithRustRekey("), sourcePath.toString());
      assertFalse(source.contains("previewPending("), sourcePath.toString());
      assertFalse(source.contains("inspectPlan("), sourcePath.toString());
    }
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

  private static int countOccurrences(String source, String needle) {
    int count = 0;
    int offset = 0;
    while ((offset = source.indexOf(needle, offset)) >= 0) {
      count++;
      offset += needle.length();
    }
    return count;
  }

  @Test
  void disruptionCostsUseStructuredProvidersAndRepriceBothBootstrapAndDayOpen() throws IOException {
    String observer =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorEconomyObserver.java");
    String classifier =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorEconomyTypedWireV1.java");
    String bootstrapClient =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorNpcEquityBootstrapClientV1.java");
    String projectionAdapter =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorEconomyCompanyProjectionAdapterV1.java");
    String rustApplication = read("rust/crates/sxb-application/src/npc_equity_bootstrap.rs");
    String rustAbi = read("rust/crates/sxb-abi/src/live_runtime_npc_equity_bootstrap_plan.rs");
    String marketOpen =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/market/"
                + "StarsectorMarketDayOpenSource.java");
    String freshBootstrap =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/persistence/"
                + "StarsectorFreshSessionBootstrap.java");
    String companyDayProjection =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorCompanyDayObservationProjectionV1.java");
    String economySnapshot =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "GameEconomySnapshot.java");

    assertTrue(observer.contains("StarsectorIndustryDisruptionEvidenceRegistryV1::resolve"));
    assertTrue(observer.contains("disruptionEvidence.permanentDamageMinorUnits()"));
    assertTrue(observer.contains("disruptionEvidence.restartCostMinorUnits()"));
    assertTrue(classifier.contains("industry.permanentDamageMinorUnits()"));
    assertTrue(classifier.contains("industry.restartCostMinorUnits()"));
    String companyObserver =
        read(
            "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                + "StarsectorCompanyLifecycleObserver.java");
    assertTrue(companyObserver.contains("StarsectorCompanyDayObservationProjectionV1"));
    assertFalse(companyObserver.contains("coveredMarketIds"));
    assertFalse(companyObserver.contains("shutdownEvidence"));
    assertTrue(
        companyDayProjection.contains(
            "SxbEconomyObservationAssemblyRequestV1KindV1.AssembleCompanyDayObservation"));
    assertTrue(
        companyDayProjection.contains(
            "SxbEconomyObservationAssemblyRequestV1KindV1.AssembleCompanyDayInitialization"));
    assertTrue(companyDayProjection.contains("toCompanyClassificationBatch"));
    assertTrue(companyDayProjection.contains("bootstrapFallback"));
    assertTrue(
        Files.notExists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                    + "StarsectorEconomyClassificationProjectionV1.java")));
    assertTrue(
        Files.notExists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/observation/"
                    + "StarsectorEconomyMetricAllocationProjectionV1.java")));
    assertTrue(bootstrapClient.contains("SxbNpcEquityBootstrapPlanRequestV1KindV1.Plan"));
    assertTrue(bootstrapClient.contains("SxbNpcEquityBootstrapPlanRequestV1KindV1.Fallback"));
    assertTrue(projectionAdapter.contains("permanentDamageMinorUnits"));
    assertTrue(projectionAdapter.contains("restartCostMinorUnits"));
    assertTrue(rustApplication.contains("NpcEquityBootstrapDisruptionEvidenceV1"));
    assertTrue(rustApplication.contains("plan_npc_equity_bootstrap_v1"));
    assertTrue(rustApplication.contains("fallback_npc_equity_bootstrap_v1"));
    assertTrue(rustApplication.contains("select_npc_equity_bootstrap_host_markets_v1"));
    assertTrue(rustAbi.contains("project_industry_disruption_for_companies_v1"));
    assertTrue(rustAbi.contains("bootstrap_markets"));
    assertTrue(bootstrapClient.contains("bootstrapMarkets"));
    assertFalse(marketOpen.contains("projectForCompanies("));
    assertFalse(freshBootstrap.contains("projectForCompanies("));
    assertFalse(freshBootstrap.contains("StarsectorEconomyCompanyProjectionAdapterV1"));
    assertFalse(freshBootstrap.contains("StarsectorCompanyObservationFactoryV1"));
    assertFalse(freshBootstrap.contains("completeObservation("));
    assertFalse(freshBootstrap.contains("shutdownEvidence"));
    assertTrue(freshBootstrap.contains("assembleCompanyDayInitialization("));
    assertTrue(freshBootstrap.contains("Optional.ofNullable(fallback)"));
    assertFalse(economySnapshot.contains("completeObservation("));
    assertTrue(marketOpen.contains("bootstrapClient"));
    assertTrue(freshBootstrap.contains("bootstrapClient.plan("));
    assertTrue(
        Files.notExists(
            PROJECT_ROOT.resolve(
                "src/starsectorAdapter/java/org/sectorbourse/adapters/starsector/nativebridge/"
                    + "StarsectorCompanyObservationFactoryV1.java")));
    assertTrue(
        Files.notExists(
            PROJECT_ROOT.resolve(
                "src/main/java/org/sectorbourse/modules/equity/"
                    + "EconomyCompanyObservationFactoryPortV1.java")));
  }

  private static void collectCallActions(String source, String marker, Set<String> actions) {
    int from = 0;
    while (true) {
      int markerIndex = source.indexOf(marker, from);
      if (markerIndex < 0) {
        return;
      }
      int open = markerIndex + marker.length() - 1;
      int close = matchingDelimiter(source, open, '(', ')');
      if (close < 0) {
        return;
      }
      addOptionActions(source.substring(open + 1, close), actions);
      from = close + 1;
    }
  }

  private static Set<String> optionActionsInMethod(String source, String signature) {
    int signatureIndex = source.indexOf(signature);
    if (signatureIndex < 0) {
      return new TreeSet<String>();
    }
    int open = source.indexOf('{', signatureIndex);
    int close = matchingDelimiter(source, open, '{', '}');
    Set<String> actions = new TreeSet<String>();
    if (open >= 0 && close > open) {
      addOptionActions(source.substring(open + 1, close), actions);
    }
    return actions;
  }

  private static void addOptionActions(String source, Set<String> actions) {
    Matcher matcher = OPTION_ACTION_PATTERN.matcher(source);
    while (matcher.find()) {
      actions.add(matcher.group());
    }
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
