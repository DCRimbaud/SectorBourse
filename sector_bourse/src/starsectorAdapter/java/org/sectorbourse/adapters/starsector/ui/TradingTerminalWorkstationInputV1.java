/*
 * 职责：处理宿主生命周期、指针/键盘/滚轮/焦点路由、Modal 关闭策略和图表交互。
 * 边界：输入只转换为 UiRoot、Action 或 session 命令，不直接写业务状态。
 * 线程/生命周期：只在战役主线程访问；retained 树与 GL 资源随当前对话框关闭释放。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.CustomUIPanelPlugin;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.AssetFilter;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ExitPlanMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ExitPlanTriggerBasis;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.MarketHeatmapScope;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.NumericInputTarget;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.OrderFilter;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.TicketFinancing;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.TicketMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.TicketSide;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyFilterPopoverV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTextFieldV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiInputEventV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiProductionDataChainV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.CompanySearchStateV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.WorkspaceId;

abstract class TradingTerminalWorkstationInputV1 extends TradingTerminalWorkstationPaintV1 {
  public void init(InteractionDialogAPI interactionDialog) {
    session().uiRuntimeLog.resetSessionBuffer();
    this.dialog = interactionDialog;
    session().numericInputTarget = null;
    this.numericInputModalHost = null;
    this.numericInputUiRoot = null;
    this.numericInputView = null;
    session().numericInputDraft = "";
    session().numericInputError = null;
    this.exitPlanModalHost = null;
    this.exitPlanUiRoot = null;
    this.exitPlanPanelView = null;
    session().exitPlanModalOpen = false;
    session().exitPlanMode = ExitPlanMode.TAKE_PROFIT;
    session().exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;
    session().exitPlanPriceDraft = "";
    session().exitPlanPercentDraft = "10";
    session().exitPlanQuantityPercentage =
        TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT;
    session().exitPlanTrailingDistanceBps = 500;
    session().exitPlanError = null;
    this.companyCatalogMigrationModalHost = null;
    this.companyCatalogMigrationUiRoot = null;
    session().companyCatalogMigrationModalOpen = false;
    session().companyCatalogMigrationPreview = null;
    session().companyCatalogMigrationResult = null;
    this.marketRankingModalHost = null;
    this.marketRankingUiRoot = null;
    this.marketRankingView = null;
    session().marketRankingOpen = false;
    session().marketCompanyCardOpen = false;
    session().campaignPauseIntent = null;
    session().performanceSessionId = UUID.randomUUID().toString();
    session().performanceReportWritten = false;
    RuntimePerformanceTelemetryV1.beginSession();
    session().runtimeSnapshot = Optional.empty();
    session().displayRuntimeSnapshot = Optional.empty();
    session().lastRuntimeFailureCode = null;
    session().renderedRuntime = Optional.empty();
    session().displayRuntime = Optional.empty();
    session().captureCampaignTimeState();
    session().escapeWasDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    this.workstationClosing = false;
    this.uiRenderFailureLogged = false;
    session().refreshCompanyCatalogMigrationPreview();
    session().chartViewport = PriceChartViewportV1.initial(0);
    session().chartPriceViewport = PriceChartPriceViewportV1.initial();
    session().chartViewportPreset = null;
    session().chartViewInstrumentId = null;
    session().chartCrosshairVisible = false;
    session().chartHoveredCandleIndex = -1;
    session().chartDragActive = false;
    session().chartDragLastPointerX = 0f;
    session().ticketCloseMode = false;
    session().positionClosePercentageDraft =
        TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT;
    session().watchlistInstrumentIds.clear();
    session().marketRegionRebuildRequested = false;
    this.workstationMarketUniverse = Collections.emptySet();
    this.workstationPositionUniverse = Collections.emptySet();
    session().watchlistInitialized = session().loadWatchlistPreference();
    session().marketPage = 0;
    if (session().navigation.current() == WorkspaceId.MARKETS) {
      session().assetFilter = AssetFilter.STOCKS;
    }
    // 新会话/重新进入终端时默认展示热力图；列表是玩家主动切换的视图，不是初始化状态。
    session().marketScreenerMode = MarketScreenerContentV1.ViewV1.HEATMAP;
    session().marketHeatmapScope = MarketHeatmapScope.INDUSTRY;
    session().marketScreenerPage = 0;
    session().marketSectorFilter = null;
    this.clearContextHeaderView();
    this.clearMarketScreenerView();
    this.clearPriceChartView();
    session().companyListScrollRow = 0;
    session().portholeVisualSettings = org.sectorbourse.ui.PortholeVisualSettingsV1.defaults();
    session().marketScrollRow = 0;
    session().marketGroupByFaction = false;
    session().companySearchState = new CompanySearchStateV1();
    session().companyFactionFilterId = null;
    session().companyIndustryFilterId = null;
    session().companyStatusFilter = null;
    this.clearCompanyRailView();
    session().orderFilter = OrderFilter.ALL;
    session().ordersViewFilter = org.sectorbourse.ui.OrdersViewFilterV1.ALL;
    session().terminalOrderHistory = false;
    session().selectedOrderId = null;
    session().ordersSearchQuery = "";
    session().ordersSearchFocused = false;
    session().ordersSortRecentFirst = true;
    session().accountActivityMode = AccountActivityModeV1.LEDGER;
    session().accountActivityPage = 0;
    session().accountCalendarCycle = Long.MIN_VALUE;
    session().accountCalendarMonth = 1;
    session().accountCalendarSelectedDay = Long.MIN_VALUE;
    session().accountPositionFilter = org.sectorbourse.ui.AccountPositionFilterV1.ALL;
    session().selectedAccountPositionRowId = "";
    session().accountCalendarOpen = false;
    session().accountCalendarScope = org.sectorbourse.ui.AccountCalendarScopeV1.MONTH;
    session().accountCalendarMetric = org.sectorbourse.ui.AccountCalendarMetricV1.AMOUNT;
    this.chartReadoutLabel = null;
    this.quotePanelState = null;
    this.chartAxisLabels = Collections.emptyList();
    this.chartPriceAxisLabels = Collections.emptyList();
    this.chartIndicatorLegendLabel = null;
    session().chartProjectionSnapshot = null;
    session().chartHistorySnapshot = null;
    session().chartHistoryInstrumentId = null;
    session().chartHistoryCache = Collections.emptyList();
    session().directPriceHistorySnapshot = null;
    session().directPriceHistoryInstrumentId = null;
    session().directPriceHistoryCache = Collections.emptyList();
    session().marketPerformancePeriod = session().loadMarketPerformancePeriodPreference();
    session().chartProjectionInstrumentId = null;
    session().chartProjectionPeriod = null;
    session().chartProjectionCache = Collections.emptyList();
    session().chartRenderSource = null;
    session().chartRenderStartIndex = -1;
    session().chartRenderEndIndex = -1;
    session().chartRenderIndicator = null;
    session().chartRenderSeries = null;
    session().chartOverlaySnapshot = null;
    session().chartOverlayInstrumentId = null;
    session().chartOverlayPointCount = -1;
    session().chartOverlayTick = Long.MIN_VALUE;
    session().chartOverlayPeriod = null;
    session().chartOverlayCache = Collections.emptyList();
    session().chartEventSnapshot = null;
    session().chartEventInstrumentId = null;
    session().chartEventPeriod = null;
    session().chartEventStartIndex = -1;
    session().chartEventEndExclusive = -1;
    session().chartEventMarkerCache = Collections.emptyList();
    session().riskTimelineSnapshot = null;
    session().riskTimelineCache = null;
    this.lastWorkstationRefreshNanos = System.nanoTime();
    this.nativeWorkstationReported = false;
    session().workstationRebuildPending = false;
    this.workstationClockAdvanceReported = false;
    session().lastMarketClockDay = Long.MIN_VALUE;
    session().lastMarketClockTick = -1;
    this.lastWorkstationClockTimestamp =
        Global.getSector() == null || Global.getSector().getClock() == null
            ? Long.MIN_VALUE
            : Global.getSector().getClock().getTimestamp();
    try {
      float screenWidth = Global.getSettings().getScreenWidth();
      float screenHeight = Global.getSettings().getScreenHeight();
      TradingWorkstationLayoutV1.Bounds window =
          TradingWorkstationLayoutV1.centeredWindow(screenWidth, screenHeight);
      workstationWidth = window.width();
      workstationHeight = window.height();
      workstationScale =
          TradingWorkstationLayoutV1.uniformScaleFor(workstationWidth, workstationHeight);
      dialog.hideTextPanel();
      // 原版 InteractionDialog 会保留独立的提示标签，clearOptions() 只删除选项而不清这段文本；
      // 透明舷窗和自定义壳层会把它以“你决定”等本地化句子透出来。显式置空后，该标签自动收为 0 宽，
      // 不影响后续文本回退路径；若初始化失败，deactivateWorkstationToTextFallback() 会恢复文本面板。
      dialog.setPromptText("");
      OptionPanelAPI initialOptions = dialog.getOptionPanel();
      if (initialOptions != null) {
        // 自定义可视层覆盖原生交互壳；清掉底层选项，避免透明舷窗把“你决定”等原版文字选项透出来。
        initialOptions.clearOptions();
      }
      dialog.setBackgroundDimAmount(0f);
      CustomPanelAPI panel = showCenteredWorkstationPanel();
      init(panel, null);
      session().nativeWorkstation = workstationRoot != null;
      if (!session().nativeWorkstation) {
        throw new IllegalStateException("custom panel did not initialize its workstation");
      }
      try {
        StarsectorVisualDialogTransparencyV1.configureInteractionDialog(dialog);
        StarsectorVisualDialogTransparencyV1.configureCustomVisual(workstationRoot);
      } catch (RuntimeException | LinkageError failure) {
        // 透明化是视觉增强；回调已经完成时必须保留自定义工作站和输入链。
        session()
            .logUiWarning("transparency configuration failed; keeping custom workstation", failure);
      }
      session()
          .logUiSummary(
              "terminalOpen width="
                  + workstationWidth
                  + " height="
                  + workstationHeight
                  + " loggingDetailed="
                  + session().displaySettings.uiLoggingDetailed());
    } catch (RuntimeException | LinkageError failure) {
      session().logUiWarning("native workstation creation failed; using text fallback", failure);
      deactivateWorkstationToTextFallback();
    }
    render();
  }

  /**
   * 在当前交互对话框的 VisualPanel 上创建居中工作台。
   *
   * <p>`showCustomVisualDialog()` 自带无法通过公开 API 清除的 dim 层，因此主 Shell 不走该入口。
   * 这里先隐藏原生视觉面板、显式设置文本面板尺寸，再重新挂载 CustomPanel，以便区域间隙真正透明。
   */
  CustomPanelAPI showCenteredWorkstationPanel() {
    if (dialog.getVisualPanel() == null) {
      throw new IllegalStateException("interaction dialog has no visual panel");
    }
    dialog.setTextWidth(workstationWidth);
    dialog.setTextHeight(workstationHeight);
    dialog.hideVisualPanel();
    CustomPanelAPI panel =
        dialog.getVisualPanel().showCustomPanel(workstationWidth, workstationHeight, this);
    if (panel == null) {
      throw new IllegalStateException("visual panel did not return a custom panel");
    }
    if (panel.getPosition() != null) {
      panel.getPosition().inMid();
    }
    return panel;
  }

  /** 初始化失败时彻底退出自定义可视层，避免剩余组件与原生选项页叠加。 */
  void deactivateWorkstationToTextFallback() {
    session().nativeWorkstation = false;
    workstationRoot = null;
    workstationContent = null;
    workstationLayout = null;
    workstationInspectorBounds = null;
    workstationPosition = null;
    workstationCallbacks = null;
    workstationRegions.clear();
    positionHitRouter.clearAll();
    clearWorkstationNavigationView();
    clearContextHeaderView();
    clearReadOnlyDataView();
    clearStaleInspectorView();
    clearTradingInspectorView();
    workstationMarketContent = null;
    clearMarketScreenerView();
    clearPriceChartView();
    closeMarketRankingOverlay();
    session().marketScreenerMode = MarketScreenerContentV1.ViewV1.HEATMAP;
    session().marketHeatmapScope = MarketHeatmapScope.INDUSTRY;
    session().marketScreenerPage = 0;
    session().marketSectorFilter = null;
    workstationMarketButtons.clear();
    clearMarketWatchToggleView();
    workstationMarketButtonTexts.clear();
    workstationMarketNameLabels.clear();
    workstationMarketChangeLabels.clear();
    if (dialog != null) {
      dialog.hideVisualPanel();
      dialog.showTextPanel();
    }
  }

  public void init(CustomPanelAPI customPanel, DialogCallbacks dialogCallbacks) {
    workstationRoot = Objects.requireNonNull(customPanel, "customPanel");
    StarsectorVisualDialogTransparencyV1.configureCustomVisual(workstationRoot);
    session().numericInputTarget = null;
    numericInputModalHost = null;
    numericInputUiRoot = null;
    numericInputView = null;
    session().numericInputDraft = "";
    session().numericInputError = null;
    companyCatalogMigrationModalHost = null;
    companyCatalogMigrationUiRoot = null;
    session().companyCatalogMigrationModalOpen = false;
    session().companyCatalogMigrationResult = null;
    session().companyCatalogMigrationPreview = null;
    marketRankingModalHost = null;
    marketRankingUiRoot = null;
    marketRankingView = null;
    session().marketRankingOpen = false;
    session().marketCompanyCardOpen = false;
    session().runtimeSnapshot = Optional.empty();
    session().displayRuntimeSnapshot = Optional.empty();
    session().lastRuntimeFailureCode = null;
    session().renderedRuntime = Optional.empty();
    session().displayRuntime = Optional.empty();
    workstationCallbacks = dialogCallbacks;
    workstationContent = null;
    workstationWorkspace = null;
    navigationSlideFromWorkspace = null;
    navigationSlideStartNanos = Long.MIN_VALUE;
    session().assetFilterSlideFrom = null;
    session().assetFilterSlideStartNanos = Long.MIN_VALUE;
    session().chartPeriodSlideFrom = null;
    session().chartPeriodSlideStartNanos = Long.MIN_VALUE;
    companySectionSlideFrom = null;
    companySectionSlideStartNanos = Long.MIN_VALUE;
    workstationShowMarketWatch = false;
    session().workstationInspectorOpen = true;
    workstationShowInspector = true;
    hoveredWorkstationRegion = null;
    hoverAccentRegion = null;
    hoverAccentBounds = null;
    hoverAccentSegments = Collections.emptyList();
    hoveredHeaderSlot = TradingWorkstationHeaderLayoutV1.SlotV1.NONE;
    workstationHeaderLayout = null;
    workstationHeaderNavigation = null;
    workstationHeaderUiRoot = null;
    workstationHeaderView = null;
    workstationHeaderLayoutDirty = false;
    clearWorkstationNavigationView();
    clearContextHeaderView();
    companyResearchUiRoot = null;
    companyResearchView = null;
    session().companyResearchSection = CompanyResearchSectionV1.OVERVIEW;
    session().companyResearchSelectionKey = "";
    session().companyNewsPage = 0;
    session().companyNewsFilter = CompanyResearchContentV1.NewsCategoryV1.ALL;
    session().companyNewsDetailRowId = "";
    companyResearchLayoutDirty = false;
    companyResearchWidth = 0f;
    clearReadOnlyDataView();
    clearStaleInspectorView();
    clearTradingInspectorView();
    clearMarketScreenerView();
    clearPriceChartView();
    session().nativeWorkstation = true;
    workstationClosing = false;
    uiRenderFailureLogged = false;
    session().escapeWasDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    render();
  }

  @Override
  public CustomUIPanelPlugin getCustomPanelPlugin() {
    return this;
  }

  @Override
  public float getNoiseAlpha() {
    return 0f;
  }

  @Override
  public void reportDismissed(int option) {
    workstationClosing = true;
    session().escapeWasDown = true;
    if (dialog != null) {
      dialog.dismiss();
    }
    releaseWorkstationReferences();
  }

  public void positionChanged(PositionAPI position) {
    workstationPosition = position;
  }

  boolean modalOverlayOpen() {
    return session().companyCatalogMigrationModalOpen
        || session().numericInputTarget != null
        || session().exitPlanModalOpen
        || session().marketRankingOpen;
  }

  void processInputEvents(List<InputEventAPI> events) {
    // 空格只切换战役时钟，不改变运行时快照、订单代际或市场 tick；输入框获得事件时优先由其自行消费。
    boolean modalInputActiveAtStart = modalOverlayOpen();
    for (InputEventAPI event : events) {
      if (session().companyCatalogMigrationModalOpen) {
        if (dispatchRetainedOverlayEvent(
            companyCatalogMigrationUiRoot,
            companyCatalogMigrationModalHost,
            event,
            session()::closeCompanyCatalogMigrationModal)) {
          event.consume();
        }
        continue;
      }
      if (session().numericInputTarget != null) {
        if (dispatchRetainedOverlayEvent(
            numericInputUiRoot, numericInputModalHost, event, session()::cancelNumericInput)) {
          event.consume();
        }
        continue;
      }
      if (session().exitPlanModalOpen) {
        if (dispatchRetainedOverlayEvent(
            exitPlanUiRoot, exitPlanModalHost, event, session()::closeExitPlanModal)) {
          event.consume();
        }
        continue;
      }
      if (session().marketRankingOpen) {
        if (dispatchRetainedOverlayEvent(
            marketRankingUiRoot,
            marketRankingModalHost,
            event,
            () -> {
              closeMarketRankingOverlay();
              renderLocal();
            })) {
          event.consume();
        }
        continue;
      }
      if (modalInputActiveAtStart) {
        // 模态已在同批事件中关闭时，本帧剩余事件仍由 finally 统一吸收，不能穿透到底层按钮。
        continue;
      }
      if (event != null
          && !event.isConsumed()
          && event.isLMBDownEvent()
          && companyRailUiRoot != null
          && companyRailView != null
          && companyRailView.searchField().isFocused()) {
        WorkstationRegion marketRegion = workstationRegions.get(WorkstationRegionId.MARKET);
        PositionAPI marketPosition =
            marketRegion == null || marketRegion.panel == null
                ? null
                : marketRegion.panel.getPosition();
        UiInputEventV1 pointer =
            marketPosition == null
                ? null
                : StarsectorUiInputMapperV1.pointerDown(event, marketPosition, workstationScale);
        if (pointer == null
            || !companyRailView.searchField().bounds().contains(pointer.x(), pointer.y())) {
          companyRailUiRoot.requestFocus(null);
        }
      }
      if (event != null
          && !event.isConsumed()
          && companyRailUiRoot != null
          && companyRailView != null
          && companyRailView.searchField().isFocused()
          && (event.isKeyDownEvent() || event.isKeyUpEvent() || event.isRepeat())) {
        UiInputEventV1 normalized = StarsectorUiInputMapperV1.key(event);
        if (normalized != null && companyRailUiRoot.dispatchInput(normalized)) {
          event.consume();
          continue;
        }
      }
      if (dispatchStockPriceChartWheel(event) || handleChartScroll(event)) {
        event.consume();
        continue;
      }
      if (handleRoutedPointerDown(UiPositionHitRouterV1.LayerV1.BASE, event)) {
        continue;
      }
      // 嵌套区域面板的输入投递受引擎焦点树影响；当前票据/账户表单有自绘输入焦点时，
      // 由父工作台兜底转发键盘事件，事件已消费时子面板会自然跳过，不会重复输入。
      if (dispatchFocusedRetainedTextFieldKey(event)) {
        continue;
      }
      if (event == null || event.isConsumed() || event.isRepeat() || !event.isKeyDownEvent()) {
        continue;
      }
      if (event.getEventValue() == Keyboard.KEY_ESCAPE) {
        session().escapeWasDown = true;
        // 嵌套子页优先消费 Esc：交易日历只退回账户总览，第二次 Esc 才关闭整个终端。
        if (dismissAccountCalendarForEscape()) {
          event.consume();
          return;
        }
        closeWorkstation();
        event.consume();
        return;
      }
      if (event.getEventValue() == Keyboard.KEY_SPACE) {
        session().toggleCampaignPause();
        event.consume();
        continue;
      }
    }
  }

  boolean dispatchFocusedRetainedTextFieldKey(InputEventAPI event) {
    if (event == null
        || event.isConsumed()
        || !event.isKeyboardEvent()
        || (!event.isKeyDownEvent() && !event.isKeyUpEvent() && !event.isRepeat())) {
      return false;
    }
    UiInputEventV1 normalized = StarsectorUiInputMapperV1.key(event);
    if (normalized == null) {
      return false;
    }
    if (dispatchFocusedTextFieldKey(tradingInspectorUiRoot, normalized)
        || dispatchFocusedTextFieldKey(companyRailUiRoot, normalized)) {
      event.consume();
      return true;
    }
    return false;
  }

  static boolean dispatchFocusedTextFieldKey(UiRoot root, UiInputEventV1 event) {
    if (root == null || !(root.keyboardFocus() instanceof TradingTextFieldV1)) {
      return false;
    }
    return root.dispatchInput(event);
  }

  /**
   * 关闭当前打开的账户日历子页，并请求下一帧重建主区与右侧检查器。
   *
   * <p>这里只改会话展示状态，不触碰账本或当前选中日期；返回 true 表示 Esc 已被日历消费， 调用方不得继续关闭整个终端。
   */
  boolean dismissAccountCalendarForEscape() {
    if (!session().accountCalendarOpen) {
      return false;
    }
    session().accountCalendarOpen = false;
    session().workstationInspectorOpen = true;
    session().workstationRebuildPending = session().nativeWorkstation;
    return true;
  }

  /** 把游戏输入交给共享浮层根；层栈负责焦点、阻断、关闭和焦点恢复。 */
  boolean dispatchRetainedOverlayEvent(
      UiRoot root, CustomPanelAPI hostPanel, InputEventAPI event, Runnable onClosed) {
    if (event == null
        || event.isConsumed()
        || root == null
        || hostPanel == null
        || hostPanel.getPosition() == null) {
      return false;
    }
    PositionAPI host = hostPanel.getPosition();
    UiInputEventV1 normalized = null;
    if (event.isLMBDownEvent()) {
      normalized = StarsectorUiInputMapperV1.pointerDown(event, host, workstationScale);
    } else if (event.isLMBUpEvent()) {
      normalized = StarsectorUiInputMapperV1.pointerUp(event, host, workstationScale);
    } else if (event.isMouseMoveEvent()) {
      normalized = StarsectorUiInputMapperV1.pointerMove(event, host, workstationScale);
    } else if (event.isMouseScrollEvent()) {
      normalized = StarsectorUiInputMapperV1.wheel(event, host, workstationScale);
    } else if (event.isKeyDownEvent() || event.isKeyUpEvent() || event.isRepeat()) {
      normalized = StarsectorUiInputMapperV1.key(event);
    }
    if (normalized == null) {
      return false;
    }
    boolean handled = root.dispatchInput(normalized);
    if (handled && event.isKeyDownEvent() && event.getEventValue() == Keyboard.KEY_ESCAPE) {
      // Esc 已用于关闭浮层时锁存到物理按键抬起，避免同一帧继续关闭主终端。
      session().escapeWasDown = true;
    }
    if (!root.topLayer().isPresent()) {
      onClosed.run();
      return true;
    }
    return handled;
  }

  void companyRailSearchChanged(String value) {
    session().companySearchState.setQuery(value == null ? "" : value);
    session().companyListScrollRow = 0;
    refreshCompanyRailContentInPlace();
  }

  void companyRailSearchSubmitted(String value) {
    companyRailSearchChanged(value);
  }

  void companyRailSearchCancelled() {
    if (companyRailUiRoot != null) {
      companyRailUiRoot.requestFocus(null);
    }
  }

  void applyCompanyRailSearch() {
    session().companyListScrollRow = 0;
    refreshCompanyRailContentInPlace();
  }

  /** 订单搜索只在字符变化时更新当前内容树；替换失败说明历史结构或选中项变化， 此时升级为一次本地重建，不能留下旧筛选动作与新查询不一致的半状态。 */
  @Override
  void ordersSearchChanged(String value) {
    session().ordersSearchQuery = value == null ? "" : value;
    session().ordersSearchFocused = true;
    if (!refreshOrdersContentInPlace()) {
      renderLocal();
    }
  }

  @Override
  void ordersSearchSubmitted(String value) {
    ordersSearchChanged(value);
  }

  @Override
  void ordersSearchCancelled() {
    session().ordersSearchFocused = false;
    if (readOnlyDataUiRoot != null) {
      readOnlyDataUiRoot.requestFocus(null);
    }
  }

  @Override
  void scrollCompanyListRows(int deltaRows) {
    if (!session().nativeWorkstation
        || workstationLayout == null
        || !session().displaySnapshot().isPresent()
        || session().navigation.current() != WorkspaceId.COMPANY_RESEARCH) {
      return;
    }
    int selectionCount =
        (session().companyFactionFilterId == null ? 0 : 1)
            + (session().companyIndustryFilterId == null ? 0 : 1)
            + (session().companyStatusFilter == null ? 0 : 1);
    int capacity =
        CompanyRailViewV1.rowCapacity(
            Math.max(1, Math.round(workstationLayout.marketWatch().height())),
            session().companyFiltersActive(),
            selectionCount);
    List<String> allKeys = session().companySelectionKeys(session().displaySnapshot().get());
    int maximumFirstRow = Math.max(0, allKeys.size() - capacity);
    int nextRow =
        Math.max(0, Math.min(maximumFirstRow, session().companyListScrollRow + deltaRows));
    if (nextRow == session().companyListScrollRow) {
      return;
    }
    session().companyListScrollRow = nextRow;
    if (refreshCompanyRailContentInPlace()) {
      return;
    }
    session().marketRegionRebuildRequested = true;
    session().workstationRebuildPending = session().nativeWorkstation;
  }

  @Override
  void scrollMarketListRows(int deltaRows) {
    if (!session().nativeWorkstation
        || workstationLayout == null
        || !session().displaySnapshot().isPresent()
        || !workstationShowMarketWatch
        || session().navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
      return;
    }
    int capacity = Math.max(1, activeMarketRowCapacity());
    List<String> allIds = session().marketIdsForWatchlist(session().displaySnapshot().get());
    int maximumFirstRow = Math.max(0, allIds.size() - capacity);
    int nextRow = Math.max(0, Math.min(maximumFirstRow, session().marketScrollRow + deltaRows));
    if (nextRow == session().marketScrollRow) {
      return;
    }
    session().marketScrollRow = nextRow;
    if (updateWorkstationMarketRows()) {
      marketRailLayoutDirty = true;
      return;
    }
    session().marketRegionRebuildRequested = true;
    session().workstationRebuildPending = session().nativeWorkstation;
  }

  @Override
  void openCompanyFilterPopover(boolean factionFilter) {
    if (!session().nativeWorkstation
        || companyRailUiRoot == null
        || companyRailView == null
        || session().navigation.current() != WorkspaceId.COMPANY_RESEARCH
        || !session().displaySnapshot().isPresent()) {
      return;
    }
    Button anchor = companyRailView.filterButton(factionFilter ? 0 : 1);
    if (!anchor.bounds().isPositive()) {
      return;
    }
    CommittedSnapshotV1 snapshot = session().displaySnapshot().get();
    String currentFilter =
        factionFilter ? session().companyFactionFilterId : session().companyIndustryFilterId;
    String selectPrefix =
        factionFilter
            ? TradingTerminalSessionController.OPTION_COMPANY_FACTION_SELECT_PREFIX
            : TradingTerminalSessionController.OPTION_COMPANY_INDUSTRY_SELECT_PREFIX;
    String allLabel =
        session()
            .productLabel(
                factionFilter
                    ? "sxb.ui.company.filter.all_factions"
                    : "sxb.ui.company.filter.all_industries",
                factionFilter ? "All factions" : "All industries",
                factionFilter ? "全部势力" : "全部行业");
    String title =
        session()
            .productLabel(
                factionFilter ? "sxb.ui.company.filter.faction" : "sxb.ui.company.filter.industry",
                factionFilter ? "Faction" : "Industry",
                factionFilter ? "势力" : "行业");
    List<CompanyFilterPopoverV1.OptionV1> options =
        new ArrayList<CompanyFilterPopoverV1.OptionV1>();
    options.add(
        new CompanyFilterPopoverV1.OptionV1(
            "", allLabel, currentFilter == null, () -> buttonPressed(selectPrefix)));
    List<String> values =
        factionFilter
            ? session().companyFactionFilterIds(snapshot)
            : session().companyIndustryFilterIds(snapshot);
    for (String value : values) {
      if (value == null || value.trim().isEmpty()) {
        continue;
      }
      String label =
          factionFilter ? session().factionDisplayName(value) : session().sectorDisplayName(value);
      if (label == null || label.trim().isEmpty()) {
        label = value;
      }
      String selectedValue = value;
      String selectedLabel = label;
      options.add(
          new CompanyFilterPopoverV1.OptionV1(
              selectedValue,
              selectedLabel,
              selectedValue.equalsIgnoreCase(currentFilter),
              () -> buttonPressed(selectPrefix + selectedValue)));
    }
    int viewportWidth = Math.max(1, Math.round(companyRailUiRoot.viewport().width()));
    int popoverWidth = Math.max(1, Math.min(260, viewportWidth - 12));
    if (popoverWidth < 120) {
      popoverWidth = Math.max(1, viewportWidth - 4);
    }
    int desiredHeight = 16 + 22 + 6 + options.size() * 32;
    int popoverHeight = Math.max(86, Math.min(280, desiredHeight));
    CompanyFilterPopoverV1 popover =
        new CompanyFilterPopoverV1(
            popoverWidth,
            popoverHeight,
            title,
            UiProductionDataChainV1.COMPANY_FILTER_OPTION_BINDING,
            options);
    companyRailUiRoot.openAnchoredLayer(
        UiLayerKindV1.POPOVER, popover, anchor.bounds(), popoverWidth, popoverHeight, anchor);
    for (UiNode target : popover.focusTargets()) {
      companyRailUiRoot.registerFocusTarget(target);
    }
    companyRailUiRoot.requestFocus(popover.initialFocus());
  }

  @Override
  void closeCompanyFilterPopover() {
    if (companyRailUiRoot != null) {
      companyRailUiRoot.closeTopLayer();
    }
  }

  /**
   * 打开公司热力图的行业筛选浮窗。
   *
   * <p>锚点来自 {@link MarketScreenerViewV1} 工具栏真实登记按钮，不写屏幕坐标；选项来自当前市场投影的
   * 行业集合，选择非空值后仍停留在公司热力图并按该行业重算色块，选择“全部行业”只清除行业条件。
   */
  void openMarketIndustryFilterPopover() {
    if (!session().nativeWorkstation
        || marketScreenerUiRoot == null
        || marketScreenerView == null
        || session().navigation.current() != WorkspaceId.MARKETS
        || session().marketScreenerMode != MarketScreenerContentV1.ViewV1.HEATMAP
        || session().marketHeatmapScope != MarketHeatmapScope.COMPANY
        || !session().displaySnapshot().isPresent()) {
      return;
    }
    Button anchor = marketScreenerView.action("market-industry-filter");
    if (!anchor.bounds().isPositive()) {
      return;
    }
    CommittedSnapshotV1 snapshot = session().displaySnapshot().get();
    String currentFilter = session().marketSectorFilter;
    List<CompanyFilterPopoverV1.OptionV1> options =
        new ArrayList<CompanyFilterPopoverV1.OptionV1>();
    options.add(
        new CompanyFilterPopoverV1.OptionV1(
            "",
            session()
                .productLabel("sxb.ui.company.filter.all_industries", "All industries", "全部行业"),
            currentFilter == null,
            () ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_MARKET_SCREENER_SECTOR_PREFIX)));
    for (String sectorId : session().marketSectorFilterIds(snapshot)) {
      String label = session().marketSectorDisplayName(sectorId);
      if (label == null || label.trim().isEmpty()) {
        label = sectorId;
      }
      options.add(
          new CompanyFilterPopoverV1.OptionV1(
              sectorId,
              label,
              sectorId.equalsIgnoreCase(currentFilter),
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_MARKET_SCREENER_SECTOR_PREFIX
                          + sectorId)));
    }
    int viewportWidth = Math.max(1, Math.round(marketScreenerUiRoot.viewport().width()));
    int popoverWidth = Math.max(1, Math.min(280, viewportWidth - 12));
    if (popoverWidth < 140) {
      popoverWidth = Math.max(1, viewportWidth - 4);
    }
    int desiredHeight = 16 + 22 + 6 + options.size() * 32;
    int popoverHeight = Math.max(86, Math.min(320, desiredHeight));
    CompanyFilterPopoverV1 popover =
        new CompanyFilterPopoverV1(
            popoverWidth,
            popoverHeight,
            session().label("sxb.ui.market.filter.industry", "Industry"),
            UiProductionDataChainV1.MARKET_INDUSTRY_FILTER_OPTION_BINDING,
            options);
    marketScreenerUiRoot.openAnchoredLayer(
        UiLayerKindV1.POPOVER, popover, anchor.bounds(), popoverWidth, popoverHeight, anchor);
    for (UiNode target : popover.focusTargets()) {
      marketScreenerUiRoot.registerFocusTarget(target);
    }
    marketScreenerUiRoot.requestFocus(popover.initialFocus());
  }

  /** 只关闭行情筛选浮窗；底层的热力图滚动、选中态和检查器状态保持不变。 */
  void closeMarketIndustryFilterPopover() {
    if (marketScreenerUiRoot != null) {
      marketScreenerUiRoot.closeTopLayer();
    }
  }

  /**
   * 请求打开当前热力图权重的排行 Modal。
   *
   * <p>这里只写会话标志并走统一的本地重建；真实宿主、遮罩、焦点与表格由 {@link #rebuildMarketRankingOverlay(float, float)}
   * 在下一次布局中一次创建，避免在按钮回调内直接 改写正在派发的保留树。
   */
  void openMarketRankingOverlay() {
    if (!session().nativeWorkstation
        || session().navigation.current() != WorkspaceId.MARKETS
        || session().marketScreenerMode != MarketScreenerContentV1.ViewV1.HEATMAP) {
      return;
    }
    closeMarketIndustryFilterPopover();
    session().marketRankingOpen = true;
    renderLocal();
  }

  /** 固定控件只扫描当前输入层，动作仍回主终端的统一 option 入口。 */
  boolean handleRoutedPointerDown(UiPositionHitRouterV1.LayerV1 layer, InputEventAPI event) {
    return positionHitRouter.dispatchPointerDown(
        layer, event, actionId -> optionSelected("", actionId));
  }

  boolean chartPointerWithinPlot(float pointerX, float pointerY) {
    return lastChartDrawWidth > 0f
        && lastChartDrawHeight > 0f
        && pointerX >= lastChartDrawX
        && pointerX <= lastChartDrawX + lastChartDrawWidth
        && pointerY >= lastChartDrawBottom
        && pointerY <= lastChartDrawBottom + lastChartDrawHeight;
  }

  /**
   * 从真实鼠标滚轮事件读取修饰键。
   *
   * <p>全局 {@code Mouse.getDWheel()} 会被引擎滚动容器或不稳定的帧边界提前清空， 而 {@link InputEventAPI} 同时携带 Ctrl/Shift
   * 状态。滚轮缩放和平移因此必须走事件路径， 不能再依赖“指针仍在图表上”这一单独猜测。
   */
  boolean handleChartScroll(InputEventAPI event) {
    return false;
  }

  /**
   * 嵌套区域面板不保证收到引擎滚轮事件；父工作台保留同一 retained K 线根作为兜底入口。
   *
   * <p>子区域先处理并消费时这里不会重复执行；仅当事件仍未被消费且当前图表已安装时转发一次。
   */
  boolean dispatchStockPriceChartWheel(InputEventAPI event) {
    if (event == null
        || event.isConsumed()
        || event.isRepeat()
        || !event.isMouseScrollEvent()
        || !session().nativeWorkstation
        || dialog == null
        || workstationClosing
        || priceChartUiRoot == null) {
      return false;
    }
    WorkstationRegion chartRegion = workstationRegions.get(WorkstationRegionId.CHART);
    PositionAPI position =
        chartRegion == null || chartRegion.panel == null ? null : chartRegion.panel.getPosition();
    if (position == null || position.getWidth() <= 0f || position.getHeight() <= 0f) {
      return false;
    }
    UiInputEventV1 wheel = StarsectorUiInputMapperV1.wheel(event, position, workstationScale);
    return wheel != null && priceChartUiRoot.dispatchInput(wheel);
  }

  static boolean chartControlDown(InputEventAPI event) {
    return event.isCtrlDown()
        || Keyboard.isKeyDown(Keyboard.KEY_LCONTROL)
        || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
  }

  static boolean chartShiftDown(InputEventAPI event) {
    return event.isShiftDown()
        || Keyboard.isKeyDown(Keyboard.KEY_LSHIFT)
        || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);
  }

  @Override
  public void buttonPressed(Object buttonId) {
    TradingWorkstationDataChainHealthV1.verifyDispatchedAction(
        session().campaignDiagnostics, buttonId);
    optionSelected("", buttonId);
  }

  @Override
  public void optionSelected(String optionText, Object optionData) {
    if (workstationClosing) {
      return;
    }
    try {
      if (session().feedbackError) {
        // 新用户动作开始前清掉上一轮错误提示；若本轮仍失败，由对应命令重新写入当前页面语义的提示。
        session().setFeedback(null, false);
      }
      session().logUiSummary("action=" + TradingTerminalSessionController.safeActionId(optionData));
      session()
          .logUiDetailed(
              "actionClass=" + (optionData == null ? "null" : optionData.getClass().getName()));
      refreshWorkstationRuntimeSnapshotForInteraction();
      session().handleOptionSelected(optionText, optionData);
    } catch (RuntimeException | LinkageError failure) {
      recoverFromUiFailure(
          "action-" + TradingTerminalSessionController.safeActionId(optionData), failure);
    }
  }

  /**
   * UI 回调的最终异常边界。
   *
   * <p>引擎按钮回调抛出的异常会直接终止游戏主循环。这里先关闭可能处于半构建状态的模态层， 再尝试一次受保护的渲染；渲染再次失败时只留下已清理状态和压缩诊断，不允许异常继续逃逸。
   */
  void recoverFromUiFailure(String operation, Throwable failure) {
    session().logUiWarning("ui recovery operation=" + operation, failure);
    session().numericInputTarget = null;
    session().numericInputDraft = "";
    session().numericInputError = null;
    numericInputUiRoot = null;
    numericInputView = null;
    exitPlanUiRoot = null;
    exitPlanPanelView = null;
    session().exitPlanModalOpen = false;
    companyCatalogMigrationUiRoot = null;
    session().companyCatalogMigrationModalOpen = false;
    marketRankingUiRoot = null;
    marketRankingView = null;
    session().marketRankingOpen = false;
    session().marketCompanyCardOpen = false;
    try {
      if (workstationRoot != null) {
        if (numericInputModalHost != null) {
          workstationRoot.removeComponent(numericInputModalHost);
        }
        if (exitPlanModalHost != null) {
          workstationRoot.removeComponent(exitPlanModalHost);
        }
        if (companyCatalogMigrationModalHost != null) {
          workstationRoot.removeComponent(companyCatalogMigrationModalHost);
        }
        if (marketRankingModalHost != null) {
          workstationRoot.removeComponent(marketRankingModalHost);
        }
      }
    } catch (RuntimeException | LinkageError cleanupFailure) {
      session().logUiWarning("ui recovery cleanup failed", cleanupFailure);
    } finally {
      numericInputModalHost = null;
      exitPlanModalHost = null;
      companyCatalogMigrationModalHost = null;
      marketRankingModalHost = null;
    }
    try {
      session()
          .setFeedback(
              session()
                  .label(
                      "sxb.ui.action.failed",
                      "The interface action did not complete. Nothing was submitted."),
              true);
    } catch (RuntimeException | LinkageError feedbackFailure) {
      session().logUiWarning("ui recovery feedback failed", feedbackFailure);
    }
    try {
      render();
    } catch (RuntimeException | LinkageError renderFailure) {
      session().workstationRebuildPending = true;
      session().logUiWarning("ui recovery render failed", renderFailure);
    }
  }

  /** 打开票据键盘数值输入，不创建嵌套 CustomVisualDialog。 */
  void openNumericInput(NumericInputTarget target) {
    if (companyRailUiRoot != null) {
      companyRailUiRoot.requestFocus(null);
    }
    session().numericInputTarget = Objects.requireNonNull(target, "target");
    switch (target) {
      case QUANTITY:
        session().numericInputDraft = session().orderQuantityDraft;
        break;
      case PRICE:
        session().numericInputDraft = session().orderPriceDraft;
        break;
      case EXIT_PLAN_PRICE:
        session().numericInputDraft = session().exitPlanPriceDraft;
        break;
      case EXIT_PLAN_PERCENT:
        session().numericInputDraft = session().exitPlanPercentDraft;
        break;
      case EXIT_PLAN_QUANTITY_PERCENT:
        session().numericInputDraft = Integer.toString(session().exitPlanQuantityPercentage);
        break;
      case CREDITS_DEPOSIT:
        session().numericInputDraft =
            Long.toString(session().tradingSettings.walletDepositCredits());
        break;
      case CREDITS_WITHDRAW:
        session().numericInputDraft =
            Long.toString(session().tradingSettings.walletWithdrawalCredits());
        break;
      default:
        throw new AssertionError("unreachable numeric input target");
    }
    session().numericInputError = null;
    session().escapeWasDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    renderLocal();
  }

  @Override
  public void optionMousedOver(String optionText, Object optionData) {
    // 终端没有依赖悬停的隐藏状态；所有命令都必须显式选择。
  }

  @Override
  public void advance(float amount) {
    if (!session().nativeWorkstation
        || dialog == null
        || Global.getSector() == null
        || workstationClosing) {
      return;
    }
    try {
      advanceFrame();
    } catch (RuntimeException | LinkageError failure) {
      recoverFromUiFailure("advance", failure);
    }
  }

  void advanceFrame() {
    if (session().workstationRebuildPending) {
      session().workstationRebuildPending = false;
      rebuildWorkstation();
      return;
    }
    releaseStaleRetainedPointerCaptures();
    if (modalOverlayOpen()) {
      // 浮层由 InputEventAPI 单次转发；这里继续轮询会让 Enter/Esc 重复执行或关闭主终端。
      return;
    }
    pollChartPointerInput();
    updateHoveredWorkstationRegion();
    boolean escapeDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    if (escapeDown && !session().escapeWasDown) {
      session().escapeWasDown = true;
      // 轮询路径与 InputEvent 路径保持同一层级语义，避免平台事件投递差异导致 Esc 直接关闭整个终端。
      if (dismissAccountCalendarForEscape()) {
        return;
      }
      closeWorkstation();
      return;
    }
    session().escapeWasDown = escapeDown;
    long nowNanos = System.nanoTime();
    updateSectorBreadthTicker(nowNanos);
    if (nowNanos - lastWorkstationRefreshNanos < WORKSTATION_REFRESH_INTERVAL_NANOS) {
      return;
    }
    lastWorkstationRefreshNanos = nowNanos;
    long timestamp = Global.getSector().getClock().getTimestamp();
    boolean refreshPulse = timestamp != lastWorkstationClockTimestamp;
    if (refreshPulse) {
      if (!workstationClockAdvanceReported) {
        workstationClockAdvanceReported = true;
        session().logUiDetailed("campaignClockAdvance=true");
      }
      lastWorkstationClockTimestamp = timestamp;
      refreshWorkstationHeaderLabels();
    }
    boolean marketClockChanged = session().marketClockNeedsAdvance(timestamp);
    if (marketClockChanged) {
      session()
          .runtimeProvider
          .advanceMarketClock(StarsectorCampaignTime.normalizeTimestamp(timestamp));
    }
    boolean runtimeChanged = marketClockChanged && session().committedRuntimeChanged();
    if (!refreshPulse) {
      return;
    }
    if (runtimeChanged) {
      session().refreshEconomySnapshot(false);
      CommittedSnapshotV1 previousRuntime = session().runtimeSnapshot.orElse(null);
      session().runtimeSnapshot =
          renderRuntimeSession(session().nativeWorkstation ? null : dialog.getTextPanel());
      session().logRuntimeDataChange(previousRuntime, session().runtimeSnapshot.orElse(null));
    }
    if (runtimeChanged) {
      refreshWorkstationDataRegions();
    }
  }

  /** 主键已物理抬起但释放事件未抵达子面板时，主动结束悬挂的拖动并提交一次。 */
  void releaseStaleRetainedPointerCaptures() {
    if (!hasAnyRetainedPointerCapture()) {
      pointerReleaseGraceStartedNanos = Long.MIN_VALUE;
      return;
    }
    boolean primaryDown;
    try {
      primaryDown = Mouse.isButtonDown(0);
    } catch (RuntimeException | LinkageError ignored) {
      return;
    }
    if (primaryDown) {
      pointerReleaseGraceStartedNanos = Long.MIN_VALUE;
      return;
    }
    long nowNanos = System.nanoTime();
    if (pointerReleaseGraceStartedNanos == Long.MIN_VALUE) {
      pointerReleaseGraceStartedNanos = nowNanos;
      return;
    }
    if (nowNanos - pointerReleaseGraceStartedNanos < POINTER_RELEASE_GRACE_NANOS) {
      return;
    }
    pointerReleaseGraceStartedNanos = Long.MIN_VALUE;
    releaseRetainedPointerCapture(tradingInspectorUiRoot);
    releaseRetainedPointerCapture(staleInspectorUiRoot);
    releaseRetainedPointerCapture(readOnlyDataUiRoot);
    releaseRetainedPointerCapture(priceChartUiRoot);
    releaseRetainedPointerCapture(marketScreenerUiRoot);
    releaseRetainedPointerCapture(marketRailUiRoot);
    releaseRetainedPointerCapture(marketWatchToggleUiRoot);
    releaseRetainedPointerCapture(companyRailUiRoot);
    releaseRetainedPointerCapture(companyResearchUiRoot);
    releaseRetainedPointerCapture(contextHeaderUiRoot);
    releaseRetainedPointerCapture(workstationHeaderUiRoot);
    releaseRetainedPointerCapture(numericInputUiRoot);
    releaseRetainedPointerCapture(exitPlanUiRoot);
    releaseRetainedPointerCapture(companyCatalogMigrationUiRoot);
  }

  boolean hasAnyRetainedPointerCapture() {
    return hasPointerCapture(tradingInspectorUiRoot)
        || hasPointerCapture(staleInspectorUiRoot)
        || hasPointerCapture(readOnlyDataUiRoot)
        || hasPointerCapture(priceChartUiRoot)
        || hasPointerCapture(marketScreenerUiRoot)
        || hasPointerCapture(marketRailUiRoot)
        || hasPointerCapture(marketWatchToggleUiRoot)
        || hasPointerCapture(companyRailUiRoot)
        || hasPointerCapture(companyResearchUiRoot)
        || hasPointerCapture(contextHeaderUiRoot)
        || hasPointerCapture(workstationHeaderUiRoot)
        || hasPointerCapture(numericInputUiRoot)
        || hasPointerCapture(exitPlanUiRoot)
        || hasPointerCapture(companyCatalogMigrationUiRoot);
  }

  static boolean hasPointerCapture(UiRoot root) {
    return root != null && root.hasPointerCapture();
  }

  static void releaseRetainedPointerCapture(UiRoot root) {
    if (hasPointerCapture(root)) {
      root.releasePointerCapture();
    }
  }

  void refreshWorkstationHeaderLabels() {
    if (workstationHeaderView != null) {
      workstationHeaderView.setContent(workstationHeaderContent(workstationHeaderNavigation));
      workstationHeaderView.setPauseControl(
          session().campaignTimeControlLabel(), session().campaignTimePaused());
      workstationHeaderLayoutDirty = true;
    }
  }

  void refreshWorkstationDataRegions() {
    if (!session().nativeWorkstation || workstationRegions.isEmpty()) {
      render();
      return;
    }
    refreshWorkstationHeaderLabels();
    Optional<CommittedSnapshotV1> displayed = session().displaySnapshot();
    CommittedSnapshotV1 currentSnapshot = displayed.orElse(null);
    boolean snapshotPresent = displayed.isPresent();
    String fingerprint = session().workstationDataFingerprint();
    boolean localStateChanged = !Objects.equals(fingerprint, lastWorkstationDataFingerprint);
    if (snapshotPresent == lastWorkstationSnapshotPresent
        && currentSnapshot == lastWorkstationDataSnapshot
        && !localStateChanged) {
      return;
    }
    boolean snapshotChanged =
        snapshotPresent != lastWorkstationSnapshotPresent
            || currentSnapshot != lastWorkstationDataSnapshot;
    lastWorkstationDataFingerprint = fingerprint;
    lastWorkstationDataSnapshot = currentSnapshot;
    lastWorkstationSnapshotPresent = snapshotPresent;
    long startedNanos = System.nanoTime();
    if (workstationShowMarketWatch
        && (session().marketRegionRebuildRequested
            || localStateChanged
            || !updateWorkstationMarketRows())) {
      rebuildWorkstationRegion(WorkstationRegionId.MARKET);
      session().marketRegionRebuildRequested = false;
    }
    if (localStateChanged || snapshotChanged) {
      rebuildWorkstationRegion(WorkstationRegionId.QUOTE);
      // 市场页只发生快照数据变化时优先原地更新热力图/表格；只有本地切换（视图、筛选、排序）
      // 或结构变化（列、工具栏、分页器）才重建 CHART，避免每个市场 tick 重新分配整棵行情树。
      boolean marketScreenerUpdatedInPlace =
          !localStateChanged
              && session().navigation.current() == WorkspaceId.MARKETS
              && updateMarketScreenerView();
      if (!marketScreenerUpdatedInPlace) {
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
      }
      rebuildWorkstationRegion(WorkstationRegionId.TICKET);
    } else {
      refreshWorkstationQuoteRegion();
      if (session().navigation.current() == WorkspaceId.INSTRUMENT) {
        refreshChartDynamicLabels();
      } else if (isSecondaryWorkspace(session().navigation.current())) {
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
        rebuildWorkstationRegion(WorkstationRegionId.TICKET);
      }
    }
    session()
        .logUiDetailed(
            "regionRefresh elapsedMs=" + ((System.nanoTime() - startedNanos) / 1_000_000L));
  }

  /**
   * 当前快照变化时只更新图表文本，不替换图表区域组件树。原生 GL 图每帧直接读取最新快照； 频繁 remove/add TooltipMakerAPI
   * 会在高速时间下留下未清除的旧文本并触发主线程卡顿。
   */
  void refreshChartDynamicLabels() {
    refreshChartReadoutLabel();
    refreshChartIndicatorLegendLabel();
    refreshChartAxisLabels();
    refreshChartPriceAxisLabels();
  }

  /** 旧非 retained 行情兜底路径的页码切换；retained 轨道改走滚轮窗口方法。 */
  void shiftMarketPage(int delta) {
    if (!session().nativeWorkstation
        || workstationLayout == null
        || !session().displaySnapshot().isPresent()
        || !workstationShowMarketWatch) {
      return;
    }
    if (session().navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
      scrollCompanyListRows(delta);
      return;
    }
    if (marketRailUiRoot != null && marketRailView != null) {
      scrollMarketListRows(delta);
      return;
    }
    int capacity = activeMarketRowCapacity();
    List<String> allIds = session().marketIdsForWatchlist(session().displaySnapshot().get());
    int pageCount = marketPageCount(allIds, capacity);
    int nextPage = Math.max(0, Math.min(pageCount - 1, session().marketPage + delta));
    if (nextPage == session().marketPage) {
      return;
    }
    session().marketPage = nextPage;
    session().marketRegionRebuildRequested = true;
    renderLocal();
  }

  int activeMarketRowCapacity() {
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    if (marketRailUiRoot != null && marketRailView != null) {
      return MarketRailViewV1.rowCapacity(
          Math.max(1, Math.round(marketBounds.height())),
          session().navigation.current() != WorkspaceId.MARKETS);
    }
    return marketRowCapacity(marketBounds.height() - 12f);
  }

  void closeWorkstation() {
    if (workstationClosing) {
      return;
    }
    workstationClosing = true;
    session().escapeWasDown = true;
    session().logUiSummary("terminalClose");
    session().uiRuntimeLog.flush();
    if (session().nativeWorkstation && workstationCallbacks != null) {
      workstationCallbacks.dismissDialog();
    } else if (dialog != null) {
      dialog.dismiss();
    }
    // showCustomPanel 路径不保证先回调 reportDismissed；立即断开组件树，避免隐藏控件继续被持有。
    releaseWorkstationReferences();
  }

  @Override
  public void backFromEngagement(EngagementResultAPI result) {
    // 终端不会发起交战，因此关闭时不需要恢复交战返回状态。
  }

  @Override
  public Object getContext() {
    return session().snapshot.orElse(null);
  }

  @Override
  public Map<String, MemoryAPI> getMemoryMap() {
    return Collections.emptyMap();
  }

  void configureWorkstationEscapeOption() {
    OptionPanelAPI options = dialog.getOptionPanel();
    options.clearOptions();
    if (session().nativeWorkstation) {
      // 原生版工作台自绘关闭按钮与全局 Esc；每次重建/关闭嵌套数值框后都重新置空
      // 原版独立提示标签，避免游戏把默认“你决定”写回后再次从透明舷窗透出。
      dialog.setPromptText("");
      return;
    }
    String close = session().localization.text(TerminalLocalization.KEY_CLOSE, "Close");
    options.addOption(close, TradingTerminalSessionController.OPTION_CLOSE);
    dialog.setOptionOnEscape(close, TradingTerminalSessionController.OPTION_CLOSE);
  }

  void rebuildWorkstation() {
    if (!session().nativeWorkstation || workstationRoot == null) {
      return;
    }
    // 重建前核对提交代际，避免跨日后仍用旧快照触发 MKT 栅栏失败再重试。
    if (session().runtimeProvider != null && session().committedRuntimeChanged()) {
      CommittedSnapshotV1 previousRuntime = session().runtimeSnapshot.orElse(null);
      session().refreshEconomySnapshot(true);
      session().runtimeSnapshot = renderRuntimeSession(null);
      session().logRuntimeDataChange(previousRuntime, session().runtimeSnapshot.orElse(null));
    }
    positionHitRouter.clear(UiPositionHitRouterV1.LayerV1.BASE);
    float width =
        workstationRoot.getPosition().getWidth() > 0f
            ? workstationRoot.getPosition().getWidth()
            : workstationWidth;
    float height =
        workstationRoot.getPosition().getHeight() > 0f
            ? workstationRoot.getPosition().getHeight()
            : workstationHeight;
    workstationWidth = width;
    workstationHeight = height;
    workstationScale = TradingWorkstationLayoutV1.uniformScaleFor(width, height);
    if (workstationWorkspace != null && workstationWorkspace != session().navigation.current()) {
      navigationSlideFromWorkspace = workstationWorkspace;
      navigationSlideStartNanos = System.nanoTime();
    }
    if (canReuseWorkstationShell(width, height)) {
      refreshWorkstationRegions();
      rebuildExitPlanOverlay(
          TradingWorkstationLayoutV1.BASE_WIDTH, TradingWorkstationLayoutV1.BASE_HEIGHT);
      rebuildCompanyCatalogMigrationOverlay(
          TradingWorkstationLayoutV1.BASE_WIDTH, TradingWorkstationLayoutV1.BASE_HEIGHT);
      rebuildNumericInputOverlay(
          TradingWorkstationLayoutV1.BASE_WIDTH, TradingWorkstationLayoutV1.BASE_HEIGHT);
      rebuildMarketRankingOverlay(
          TradingWorkstationLayoutV1.BASE_WIDTH, TradingWorkstationLayoutV1.BASE_HEIGHT);
      return;
    }
    if (workstationContent != null) {
      workstationRoot.removeComponent(workstationContent);
    }
    quotePanelState = null;
    workstationContent = workstationRoot.createCustomPanel(width, height, new ContentPanelPlugin());
    workstationRoot.addComponent(workstationContent).inTL(0f, 0f);
    session().workstationChartVisible = false;
    session().workstationChartInstrumentId = null;
    clearWorkstationNavigationView();
    workstationHeaderNavigation = null;
    sectorBreadthTickerSnapshot = null;
    sectorBreadthTickerEntries = Collections.emptyList();
    lastWorkstationDataFingerprint = null;
    lastWorkstationDataSnapshot = null;
    lastWorkstationSnapshotPresent = false;
    workstationLayout =
        TradingWorkstationLayoutV1.resolve(
            TradingWorkstationLayoutV1.BASE_WIDTH,
            TradingWorkstationLayoutV1.BASE_HEIGHT,
            session().navigation.current() == WorkspaceId.ACCOUNT,
            session().navigation.current() == WorkspaceId.INSTRUMENT
                && session().displaySettings.showParticipantAttribution(),
            shouldShowMarketWatch(session().navigation.current()),
            shouldShowInspector(),
            shouldShowQuoteStrip());
    workstationInspectorBounds = shouldShowInspector() ? workstationLayout.ticket() : null;
    workstationHeaderLayout =
        TradingWorkstationHeaderLayoutV1.resolve(
            workstationLayout.header().width(), workstationLayout.header().height());
    workstationWorkspace = session().navigation.current();
    workstationShowMarketWatch = shouldShowMarketWatch(session().navigation.current());
    workstationShowInspector = shouldShowInspector();
    createWorkstationRegions();
    TradingWorkstationLayoutV1.Bounds market = workstationLayout.marketWatch();
    TradingWorkstationLayoutV1.Bounds quote = workstationLayout.quote();
    TradingWorkstationLayoutV1.Bounds chart = workstationLayout.chart();
    beginWorkstationRegion(WorkstationRegionId.HEADER);
    buildWorkstationHeader(width);
    if (workstationShowMarketWatch) {
      beginWorkstationRegion(WorkstationRegionId.MARKET);
      if (session().navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
        buildWorkstationCompanyList(
            market.x() + 6f, market.y() + 6f, market.width() - 12f, market.height() - 12f);
      } else {
        buildWorkstationMarketList(
            market.x() + 6f, market.y() + 6f, market.width() - 12f, market.height() - 12f);
      }
    } else {
      workstationMarketContent = null;
      workstationMarketButtons.clear();
      clearMarketWatchToggleView();
      workstationMarketButtonTexts.clear();
      workstationMarketNameLabels.clear();
      workstationMarketChangeLabels.clear();
    }
    session().marketRegionRebuildRequested = false;
    if (quote.width() > 0f && quote.height() > 0f) {
      beginWorkstationRegion(WorkstationRegionId.QUOTE);
      buildWorkstationQuoteRegion(quote.x(), quote.y(), quote.width(), quote.height());
    } else {
      // 行情页不创建顶部概览区域；主动清理 retained 头引用，避免切换工作区后残留旧组件。
      clearContextHeaderView();
      quotePanelState = null;
    }
    if (session().navigation.current() == WorkspaceId.INSTRUMENT) {
      beginWorkstationRegion(WorkstationRegionId.CHART);
      try {
        buildWorkstationPriceChart(chart.x(), chart.y(), chart.width(), chart.height());
      } catch (RuntimeException | LinkageError failure) {
        SectorBourseDiagnosticLog.warnWithReason(
            TradingTerminalSessionController.LOG,
            "SXB-UI-CHART-REGION",
            "price chart build",
            failure);
        session().logUiWarning("price chart region failed; using an empty chart state", failure);
        renderChartRegionFailure(chart);
      }
    } else if (session().navigation.current() == WorkspaceId.MARKETS) {
      beginWorkstationRegion(WorkstationRegionId.CHART);
      buildMarketScreenerView(chart.width(), chart.height());
    } else {
      beginWorkstationRegion(WorkstationRegionId.CHART);
      buildSecondaryWorkspaceContent(
          session().navigation.current(), chart.x(), chart.width(), chart.height());
    }
    if (workstationShowInspector && workstationInspectorBounds != null) {
      beginWorkstationRegion(WorkstationRegionId.TICKET);
      buildWorkstationTicket(
          workstationInspectorBounds.x(),
          workstationInspectorBounds.y(),
          workstationInspectorBounds.width(),
          workstationInspectorBounds.height());
    }
    activeWorkstationRegion = null;
    rebuildExitPlanOverlay(
        TradingWorkstationLayoutV1.BASE_WIDTH, TradingWorkstationLayoutV1.BASE_HEIGHT);
    rebuildCompanyCatalogMigrationOverlay(
        TradingWorkstationLayoutV1.BASE_WIDTH, TradingWorkstationLayoutV1.BASE_HEIGHT);
    rebuildNumericInputOverlay(
        TradingWorkstationLayoutV1.BASE_WIDTH, TradingWorkstationLayoutV1.BASE_HEIGHT);
    rebuildMarketRankingOverlay(
        TradingWorkstationLayoutV1.BASE_WIDTH, TradingWorkstationLayoutV1.BASE_HEIGHT);
    lastWorkstationDataFingerprint = session().workstationDataFingerprint();
    lastWorkstationDataSnapshot = session().displaySnapshot().orElse(null);
    lastWorkstationSnapshotPresent = session().displaySnapshot().isPresent();
    workstationBuiltScale = workstationScale;
    uiRenderFailureLogged = false;
    if (!nativeWorkstationReported) {
      nativeWorkstationReported = true;
      session().logUiDetailed("nativeWorkstationInitialized=" + width + "x" + height);
    }
  }

  Optional<CommittedSnapshotV1> renderRuntimeSession(TextPanelAPI text) {
    int readState = session().readRuntimeSnapshot();
    if (readState != TradingTerminalSessionController.RUNTIME_READ_AVAILABLE) {
      if (text != null) {
        boolean unavailable =
            readState == TradingTerminalSessionController.RUNTIME_READ_UNAVAILABLE;
        text.addPara(
            session()
                .label(
                    unavailable ? "sxb.ui.runtime.unavailable" : "sxb.ui.runtime.error",
                    unavailable
                        ? "The trading service is temporarily unavailable."
                        : "The trading service status is temporarily unreadable."),
            legacyWarningTextColor());
      }
      // 返回空值会主动禁用预览、提交和撤单选项；回退到旧快照会让玩家基于运行时已无法证明有效的状态交易。
      return Optional.empty();
    }
    CommittedSnapshotV1 snapshot = session().runtimeSnapshot.get();
    TradingRuntimeSessionV1 runtime = session().renderedRuntime.get();
    if (text != null) {
      CashTradingAccountReadViewV1 account = snapshot.account();
      Optional<FillStagedCommitMarketStateV1> market = session().selectedMarket(snapshot);
      int positions = snapshot.positionLots().size();
      int activeOrders = snapshot.activeOrders().size();
      text.addPara(
          session().label("sxb.ui.runtime.section", "Trading session")
              + " | "
              + session().label("sxb.ui.status.data", "DATA")
              + " "
              + session().workstationDataStateText(),
          legacyInfoTextColor());
      if (session().showsAccountSummary()) {
        text.addPara(
            session().label("sxb.ui.runtime.account", "Account")
                + " | "
                + session().label("sxb.ui.runtime.cash_balance", "Cash balance")
                + ": "
                + session().money(account.cashFree().minorUnits())
                + " | "
                + session().label("sxb.ui.runtime.reserved", "Reserved cash")
                + ": "
                + session().money(account.orderReserved().minorUnits())
                + " | "
                + session().label("sxb.ui.runtime.position_value", "Position value")
                + ": "
                + session().money(snapshot.positionValueMinorUnits()));
        text.addPara(
            session().label("sxb.ui.runtime.positions", "Position lots")
                + ": "
                + positions
                + " | "
                + session().label("sxb.ui.runtime.active_orders", "Active orders")
                + ": "
                + activeOrders);
      }
      if (session().showsRisk()) {
        renderRisk(text, snapshot);
      }
      if (session().navigation.current() == WorkspaceId.MARKETS
          && session().assetFilter != AssetFilter.FUTURES
          && snapshot.markets().size() > 1) {
        renderMarketDirectory(text, snapshot);
      }
      if (market.isPresent() && session().showsQuote()) {
        FillStagedCommitMarketStateV1 state = market.get();
        String instrumentId = state.snapshot().instrumentId();
        String companyName = session().instrumentDisplayName(instrumentId);
        String line =
            session().label("sxb.ui.runtime.instrument", "Instrument")
                + ": "
                + companyName
                + " | "
                + session().label("sxb.ui.runtime.reference_price", "Reference price")
                + ": "
                + session().money(state.snapshot().cleanMark().raw())
                + " | "
                + session().label("sxb.ui.runtime.bid", "Bid")
                + ": "
                + session().money(state.snapshot().bid().raw())
                + " | "
                + session().label("sxb.ui.runtime.ask", "Ask")
                + ": "
                + session().money(state.snapshot().ask().raw());
        LabelAPI label = text.addPara(line);
        applyCompanyNameHighlight(
            label, label.getText(), line, companyName, session().companyNameColor(instrumentId));
        renderPriceChange(text, snapshot, state);
      }
      if (session().navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
        renderCompanyResearch(text, snapshot, runtime);
      }
      if (session().showsOrders()) {
        renderActiveOrders(text, snapshot, snapshot.activeOrders());
      }
      if (session().navigation.current() == WorkspaceId.ORDERS) {
        renderRecentFills(text, snapshot.account().recentFills());
      }
    }
    return session().runtimeSnapshot;
  }

  void openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType ticketType) {
    if (routeLegacyStockDialogToNativeTicket(ticketType, false)) {
      return;
    }
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            240f,
            session().label("sxb.ui.input.quantity_title", "Order quantity"),
            session().label("sxb.ui.input.quantity_prompt", "Enter a whole number of units."),
            Long.toString(session().tradingSettings.primaryOrderQuantity()),
            session().label("sxb.ui.command.submit", "Confirm"),
            session().label("sxb.ui.command.cancel", "Cancel"),
            session()
                .label(
                    "sxb.ui.input.invalid",
                    "The value is invalid. Check the amount, quantity, and decimal places."),
            value ->
                session()
                    .submitTicket(
                        ticketType,
                        TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parseQuantity(
                            value)));
    input.setOnDismissed(this::restoreWorkstationAfterInput);
    dialog.showCustomVisualDialog(460f, 280f, input);
  }

  void openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType ticketType) {
    if (routeLegacyStockDialogToNativeTicket(ticketType, true)) {
      return;
    }
    Optional<CommittedSnapshotV1> current = session().runtimeSnapshot;
    if (!current.isPresent() || !session().selectedMarket(current.get()).isPresent()) {
      session()
          .setFeedback(
              session().label("sxb.ui.order.no_market", "No committed market is available."), true);
      render();
      return;
    }
    FillStagedCommitMarketStateV1 market = session().selectedMarket(current.get()).get();
    String initialPrice =
        TradingTerminalSessionController.priceText(
            ticketType == CashOrderTicketFactoryV1.TicketType.LIMIT_SELL
                ? market.snapshot().ask()
                : market.snapshot().bid());
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            300f,
            session().label("sxb.ui.input.order_ticket_title", "Custom order ticket"),
            session().label("sxb.ui.input.quantity_prompt", "Enter a whole number of units."),
            Long.toString(session().tradingSettings.primaryOrderQuantity()),
            session()
                .label(
                    "sxb.ui.input.price_prompt", "Enter a price with up to four decimal places."),
            initialPrice,
            session().label("sxb.ui.command.submit", "Confirm"),
            session().label("sxb.ui.command.cancel", "Cancel"),
            session()
                .label(
                    "sxb.ui.input.invalid",
                    "The value is invalid. Check the amount, quantity, and decimal places."),
            (quantityText, priceText) ->
                session()
                    .submitCustomTicket(
                        ticketType,
                        TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parseQuantity(
                            quantityText),
                        TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parsePrice(
                            priceText)));
    input.setOnDismissed(this::restoreWorkstationAfterInput);
    dialog.showCustomVisualDialog(460f, 340f, input);
  }

  /**
   * 原生工作台中的旧 option 股票入口只切换票据字段并打开同根数字覆盖层。
   *
   * <p>该路径不创建第二个 CustomVisualDialog，也不读取或提交交易；玩家仍需在主票据上执行唯一一次提交。
   *
   * @return 是否由原生工作台接管
   */
  boolean routeLegacyStockDialogToNativeTicket(
      CashOrderTicketFactoryV1.TicketType ticketType, boolean priceTarget) {
    if (!session().nativeWorkstation) {
      return false;
    }
    switch (ticketType) {
      case MARKET_BUY:
        session().ticketSide = TicketSide.BUY;
        session().ticketMode = TicketMode.MARKET;
        session().ticketFinancing = TicketFinancing.CASH;
        break;
      case MARKET_SELL:
        session().ticketSide = TicketSide.SELL;
        session().ticketMode = TicketMode.MARKET;
        session().ticketFinancing = TicketFinancing.CASH;
        break;
      case LIMIT_BUY:
        session().ticketSide = TicketSide.BUY;
        session().ticketMode = TicketMode.LIMIT;
        session().ticketFinancing = TicketFinancing.CASH;
        break;
      case LIMIT_SELL:
        session().ticketSide = TicketSide.SELL;
        session().ticketMode = TicketMode.LIMIT;
        session().ticketFinancing = TicketFinancing.CASH;
        break;
      case STOP_SELL:
        session().ticketSide = TicketSide.SELL;
        session().ticketMode = TicketMode.STOP;
        session().ticketFinancing = TicketFinancing.CASH;
        break;
      case OPEN_SHORT_MARKET:
        session().ticketSide = TicketSide.SELL;
        session().ticketMode = TicketMode.MARKET;
        session().ticketFinancing = TicketFinancing.SHORT_OPEN;
        break;
      case OPEN_SHORT_LIMIT:
        session().ticketSide = TicketSide.SELL;
        session().ticketMode = TicketMode.LIMIT;
        session().ticketFinancing = TicketFinancing.SHORT_OPEN;
        break;
      case CLOSE_SHORT_MARKET:
        session().ticketSide = TicketSide.BUY;
        session().ticketMode = TicketMode.MARKET;
        session().ticketFinancing = TicketFinancing.SHORT_CLOSE;
        break;
      case CLOSE_SHORT_LIMIT:
        session().ticketSide = TicketSide.BUY;
        session().ticketMode = TicketMode.LIMIT;
        session().ticketFinancing = TicketFinancing.SHORT_CLOSE;
        break;
      default:
        throw new AssertionError("unreachable ticket type");
    }
    session().navigation = session().navigation.select(WorkspaceId.INSTRUMENT);
    session().workstationInspectorOpen = true;
    if (priceTarget && session().ticketMode != TicketMode.MARKET) {
      Optional<CommittedSnapshotV1> current = session().runtimeSnapshot;
      Optional<FillStagedCommitMarketStateV1> market =
          current.isPresent() ? session().selectedMarket(current.get()) : Optional.empty();
      if (!market.isPresent()) {
        session()
            .setFeedback(
                session().label("sxb.ui.order.no_market", "No committed market is available."),
                true);
        render();
        return true;
      }
      session().orderPriceDraft =
          TradingTerminalSessionController.priceText(
              session().defaultConditionalPrice(market.get()));
      session().workstationRebuildPending = true;
      openNumericInput(NumericInputTarget.PRICE);
      return true;
    }
    session().workstationRebuildPending = true;
    openNumericInput(NumericInputTarget.QUANTITY);
    return true;
  }

  void openCustomCreditsDialog(boolean deposit) {
    if (session().nativeWorkstation) {
      openNumericInput(
          deposit ? NumericInputTarget.CREDITS_DEPOSIT : NumericInputTarget.CREDITS_WITHDRAW);
      return;
    }
    long defaultAmount =
        deposit
            ? session().tradingSettings.walletDepositCredits()
            : session().tradingSettings.walletWithdrawalCredits();
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            240f,
            session().label("sxb.ui.input.credits_title", "Credit amount"),
            session().label("sxb.ui.input.credits_prompt", "Enter a whole number of credits."),
            Long.toString(defaultAmount),
            session().label("sxb.ui.command.submit", "Confirm"),
            session().label("sxb.ui.command.cancel", "Cancel"),
            session()
                .label(
                    "sxb.ui.input.invalid",
                    "The value is invalid. Check the amount, quantity, and decimal places."),
            value -> {
              long credits =
                  TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parseCredits(value);
              if (deposit) {
                session().depositCredits(credits);
              } else {
                session().withdrawCredits(credits);
              }
            });
    input.setOnDismissed(this::restoreWorkstationAfterInput);
    dialog.showCustomVisualDialog(460f, 280f, input);
  }

  void restoreWorkstationAfterInput() {
    if (!session().nativeWorkstation || dialog == null) {
      return;
    }
    try {
      // 输入 Modal 关闭后恢复主 VisualPanel，再复用原 CustomPanel 树。
      dialog.showVisualPanel();
      rebuildWorkstation();
      render();
    } catch (RuntimeException | LinkageError failure) {
      session().logUiWarning("native workstation restore failed; using text fallback", failure);
      deactivateWorkstationToTextFallback();
      render();
    }
  }

  void configureOptions(Optional<CommittedSnapshotV1> current) {
    OptionPanelAPI options = dialog.getOptionPanel();
    options.clearOptions();
    if (current.isPresent()) {
      session().ensureSelectedMarket(current.get());
    }
    addWorkspaceOptions(options);
    addTestToolOptions(options);
    if (session().allowsEquityOrderActions()
        && current.isPresent()
        && (session().navigation.current() == WorkspaceId.MARKETS
            || session().navigation.current() == WorkspaceId.INSTRUMENT)) {
      addMarketSelectionOptions(options, current.get());
    }
    if (session().allowsEquityOrderActions()
        && current.isPresent()
        && session().navigation.current() == WorkspaceId.INSTRUMENT
        && session().selectedMarket(current.get()).isPresent()) {
      addTradeOptions(options, current);
    }
    if (current.isPresent() && session().navigation.current() == WorkspaceId.ACCOUNT) {
      WalletRecoverySnapshotV1 recoverySnapshot = session().walletRecoverySnapshot();
      if (recoverySnapshot.normalWalletOperationsAllowed()) {
        options.addOption(
            String.format(
                Locale.ROOT,
                session().label("sxb.ui.wallet.deposit_1000", "Deposit %s"),
                session()
                    .money(
                        Money.ofCredits(session().tradingSettings.walletDepositCredits())
                            .minorUnits())),
            TradingTerminalSessionController.OPTION_DEPOSIT_ONE_THOUSAND);
        options.addOption(
            String.format(
                Locale.ROOT,
                session().label("sxb.ui.wallet.withdraw_1000", "Withdraw %s"),
                session()
                    .money(
                        Money.ofCredits(session().tradingSettings.walletWithdrawalCredits())
                            .minorUnits())),
            TradingTerminalSessionController.OPTION_WITHDRAW_ONE_THOUSAND);
        options.addOption(
            session().label("sxb.ui.wallet.custom_deposit", "Custom deposit"),
            TradingTerminalSessionController.OPTION_CUSTOM_DEPOSIT);
        options.addOption(
            session().label("sxb.ui.wallet.custom_withdraw", "Custom withdrawal"),
            TradingTerminalSessionController.OPTION_CUSTOM_WITHDRAW);
      }
    }
    if (current.isPresent() && session().navigation.current() == WorkspaceId.ORDERS) {
      options.addOption(
          session()
              .label(
                  session().terminalOrderHistory
                      ? "sxb.ui.orders.show_active"
                      : "sxb.ui.orders.show_history",
                  session().terminalOrderHistory ? "Show working orders" : "Show order history"),
          TradingTerminalSessionController.OPTION_ORDER_HISTORY_TOGGLE);
      if (!session().terminalOrderHistory) {
        addCancelOptions(options, current.get());
      }
    }
    if (current.isPresent()
        && session().navigation.current() == WorkspaceId.COMPANY_RESEARCH
        && session().terminationSettlementReady(current.get())) {
      options.addOption(
          session()
              .label(
                  "sxb.ui.company.settle_termination",
                  "Settle delisted position at the certified reference price"),
          TradingTerminalSessionController.OPTION_SETTLE_TERMINATION);
    }
    if (session().navigation.current() == WorkspaceId.DIAGNOSTICS) {
      options.addOption(
          session().label("sxb.ui.command.export_diagnostics", "Export diagnostics"),
          TradingTerminalSessionController.OPTION_EXPORT_DIAGNOSTICS);
    }
    String refresh = session().localization.text(TerminalLocalization.KEY_REFRESH, "Refresh");
    String close = session().localization.text(TerminalLocalization.KEY_CLOSE, "Close");
    options.addOption(refresh, TradingTerminalSessionController.OPTION_REFRESH);
    options.addOption(close, TradingTerminalSessionController.OPTION_CLOSE);
    dialog.setOptionOnEscape(close, TradingTerminalSessionController.OPTION_CLOSE);
  }

  void addWorkspaceOptions(OptionPanelAPI options) {
    for (WorkspaceId workspace :
        new WorkspaceId[] {
          WorkspaceId.INSTRUMENT,
          WorkspaceId.MARKETS,
          WorkspaceId.ORDERS,
          WorkspaceId.ACCOUNT,
          WorkspaceId.COMPANY_RESEARCH,
          WorkspaceId.DIAGNOSTICS
        }) {
      if (!session().displaySettings.canNavigateTo(workspace)) {
        continue;
      }
      String prefix = workspace == session().navigation.current() ? "> " : "";
      options.addOption(
          prefix + session().workspaceLabel(workspace),
          TradingTerminalSessionController.OPTION_WORKSPACE_PREFIX + workspace.id());
    }
  }

  void addTestToolOptions(OptionPanelAPI options) {
    // 测试工具只出现在诊断工作区，保持正常交易页的紧凑布局；长期场景在对话框外持久化，并在此恢复。
    if (!session().testTools.enabled()
        || session().navigation.current() != WorkspaceId.DIAGNOSTICS) {
      return;
    }
    for (TerminalTestToolHost.Action action : session().testTools.actions()) {
      // SXB-RISK: 测试动作故意显示在生产终端选项旁，便于一次性存档快速铺量。修改由宿主执行，对话框本身不直接访问游戏对象。
      String actionLabel = session().label(action.labelKey(), action.fallbackLabel());
      Object[] formatArgs = action.formatArgs();
      if (formatArgs.length > 0) {
        actionLabel = String.format(Locale.ROOT, actionLabel, formatArgs);
      }
      options.addOption(
          actionLabel, TradingTerminalSessionController.OPTION_TEST_PREFIX + action.id());
    }
  }

  void addMarketSelectionOptions(OptionPanelAPI options, CommittedSnapshotV1 current) {
    if (current.markets().size() <= 1) {
      return;
    }
    for (String instrumentId : new ArrayList<String>(current.markets().keySet())) {
      options.addOption(
          String.format(
              Locale.ROOT,
              session().label("sxb.ui.market.select", "Market: %s"),
              session().instrumentDisplayName(instrumentId)),
          TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId);
    }
  }

  void addTradeOptions(OptionPanelAPI options, Optional<CommittedSnapshotV1> current) {
    options.addOption(
        String.format(
            Locale.ROOT,
            session().label("sxb.ui.order.buy_one", "Buy %d at market"),
            session().tradingSettings.primaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_BUY_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            session().label("sxb.ui.order.buy_ten", "Buy %d at market"),
            session().tradingSettings.secondaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_BUY_TEN);
    options.addOption(
        String.format(
            Locale.ROOT,
            session().label("sxb.ui.order.sell_one", "Sell %d at market"),
            session().tradingSettings.primaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_SELL_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            session().label("sxb.ui.order.sell_ten", "Sell %d at market"),
            session().tradingSettings.secondaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_SELL_TEN);
    options.addOption(
        String.format(
            Locale.ROOT,
            session().label("sxb.ui.order.limit_buy_one", "Buy %d at bid (limit)"),
            session().tradingSettings.primaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_LIMIT_BUY_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            session().label("sxb.ui.order.limit_sell_one", "Sell %d at ask (limit)"),
            session().tradingSettings.primaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_LIMIT_SELL_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            session().label("sxb.ui.order.stop_sell_one", "Protect %d units with %s%% stop"),
            session().tradingSettings.primaryOrderQuantity(),
            TradingTerminalSessionController.percent(
                session().tradingSettings.stopTriggerDiscountBps())),
        TradingTerminalSessionController.OPTION_STOP_SELL_ONE);
    options.addOption(
        session().label("sxb.ui.order.custom_market_buy", "Custom market buy"),
        TradingTerminalSessionController.OPTION_CUSTOM_MARKET_BUY);
    options.addOption(
        session().label("sxb.ui.order.custom_market_sell", "Custom market sell"),
        TradingTerminalSessionController.OPTION_CUSTOM_MARKET_SELL);
    options.addOption(
        session().label("sxb.ui.order.custom_limit_buy", "Custom limit buy"),
        TradingTerminalSessionController.OPTION_CUSTOM_LIMIT_BUY);
    options.addOption(
        session().label("sxb.ui.order.custom_limit_sell", "Custom limit sell"),
        TradingTerminalSessionController.OPTION_CUSTOM_LIMIT_SELL);
    options.addOption(
        session().label("sxb.ui.order.custom_stop_sell", "Custom stop price"),
        TradingTerminalSessionController.OPTION_CUSTOM_STOP_SELL);
    options.addOption(
        session().label("sxb.ui.order.toggle_time_in_force", "Order duration")
            + ": "
            + session().orderTimeInForceText(session().orderTimeInForce)
            + " / "
            + session()
                .orderTimeInForceText(
                    session().orderTimeInForce == TimeInForce.GTC
                        ? TimeInForce.DAY
                        : TimeInForce.GTC),
        TradingTerminalSessionController.OPTION_TOGGLE_TIME_IN_FORCE);
    OptionalLong sellable = session().sellableQuantity(current);
    if (sellable.isPresent()) {
      options.addOption(
          session().label("sxb.ui.order.sell_all_market", "Sell all at market"),
          TradingTerminalSessionController.OPTION_SELL_ALL_MARKET);
      options.addOption(
          session().label("sxb.ui.order.sell_all_limit", "Sell all at ask (limit)"),
          TradingTerminalSessionController.OPTION_SELL_ALL_LIMIT);
      options.addOption(
          String.format(
              Locale.ROOT,
              session().label("sxb.ui.order.stop_all", "Protect all with %s%% stop"),
              TradingTerminalSessionController.percent(
                  session().tradingSettings.stopTriggerDiscountBps())),
          TradingTerminalSessionController.OPTION_STOP_ALL);
    }
  }

  void addCancelOptions(OptionPanelAPI options, CommittedSnapshotV1 current) {
    for (OrderReadViewV1 view : current.activeOrders()) {
      // 标签刻意保持简短，但 optionData 保留乐观撤单命令所需的完整订单 ID。
      String label =
          session().label("sxb.ui.order.cancel", "Cancel")
              + " "
              + session().sideText(view.order().side())
              + " "
              + session().instrumentDisplayName(view.order().instrumentId())
              + " "
              + view.order().requestedQuantity().units();
      options.addOption(
          label, TradingTerminalSessionController.OPTION_CANCEL_PREFIX + view.order().orderId());
    }
  }

  void updatePositionCloseCardLabels() {
    if (activeTradingTicketView == null) {
      return;
    }
    if (activeTradingTicketView.hasText("position-close-percentage")) {
      activeTradingTicketView
          .text("position-close-percentage")
          .setText(session().positionClosePercentageText());
    }
    if (activeTradingTicketView.hasText("position-close-quantity")) {
      activeTradingTicketView
          .text("position-close-quantity")
          .setText(session().positionCloseQuantityText());
    }
  }
}
