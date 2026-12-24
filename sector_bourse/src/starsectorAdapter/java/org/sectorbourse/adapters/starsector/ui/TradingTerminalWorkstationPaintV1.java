/*
 * 职责：执行 Starsector CustomPanel/OpenGL 背景、边框、图表和 retained 渲染上下文绘制。
 * 边界：不解释交易规则；布局几何和内容均来自父层，失败只影响当前 UI 生命周期。
 * 线程/生命周期：只在战役主线程访问；retained 树与 GL 资源随当前对话框关闭释放。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.UIComponentAPI;
import java.awt.Color;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.AccountActivityMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ChartMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ExitPlanMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ExitPlanTriggerBasis;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.OrderFilter;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorBitmapFontV1;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorUiRenderContext;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.ui.CompanySearchStateV1;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartBarGeometryV1;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartTechnicalIndicatorsV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
import org.sectorbourse.ui.TradingWorkstationSurfaceV1;
import org.sectorbourse.ui.WorkspaceId;

abstract class TradingTerminalWorkstationPaintV1 extends TradingTerminalWorkstationLayoutV1 {
  void drawWorkstationPanelOutline(TradingWorkstationLayoutV1.Bounds bounds, float alpha) {
    if (bounds == null || bounds.width() <= 0f || bounds.height() <= 0f) {
      return;
    }
    drawWorkstationGlassRim(bounds, alpha, TradingWorkstationChromeV1.PANEL_RADIUS, 1f);
  }

  /** 外圈冷色细线、半透明浅蓝玻璃带与内侧白色高光组成统一的面板玻璃包边。 */
  void drawWorkstationGlassRim(
      TradingWorkstationLayoutV1.Bounds bounds, float alpha, float radius, float bandScale) {
    float strength = clamp01(alpha);
    float scale = Math.max(0.6f, Math.min(1.2f, bandScale));
    float outerInset = 0.55f;
    float tintInset = 1.55f * scale;
    float highlightInset = 2.75f * scale;
    float safeRadius =
        Math.max(1f, Math.min(radius, Math.min(bounds.width(), bounds.height()) * 0.5f));
    drawRoundedLocalOutline(
        WORKSTATION_EDGE,
        bounds.x() + outerInset,
        bounds.y() + outerInset,
        Math.max(1f, bounds.width() - outerInset * 2f),
        Math.max(1f, bounds.height() - outerInset * 2f),
        Math.max(1f, safeRadius - outerInset),
        strength * TradingWorkstationChromeV1.GLASS_RIM_OUTER_ALPHA,
        TradingWorkstationChromeV1.GLASS_RIM_OUTER_WIDTH);
    drawRoundedLocalOutline(
        WORKSTATION_RIM_TINT,
        bounds.x() + tintInset,
        bounds.y() + tintInset,
        Math.max(1f, bounds.width() - tintInset * 2f),
        Math.max(1f, bounds.height() - tintInset * 2f),
        Math.max(1f, safeRadius - tintInset),
        strength * TradingWorkstationChromeV1.GLASS_RIM_TINT_ALPHA,
        TradingWorkstationChromeV1.GLASS_RIM_TINT_WIDTH * scale);
    drawRoundedLocalOutline(
        WORKSTATION_RIM_HIGHLIGHT,
        bounds.x() + highlightInset,
        bounds.y() + highlightInset,
        Math.max(1f, bounds.width() - highlightInset * 2f),
        Math.max(1f, bounds.height() - highlightInset * 2f),
        Math.max(1f, safeRadius - highlightInset),
        strength * TradingWorkstationChromeV1.GLASS_RIM_HIGHLIGHT_ALPHA,
        TradingWorkstationChromeV1.GLASS_RIM_HIGHLIGHT_WIDTH);
  }

  boolean entryTitleMotionActive() {
    return entryTitleMotion != null && entryTitleMotion.isActive();
  }

  float entryMainAlpha() {
    return entryTitleMotion == null ? 1f : clamp01(entryTitleMotion.mainAlpha());
  }

  void completeEntryMotion(String reason) {
    if (entryTitleMotion == null) {
      return;
    }
    boolean skipped = entryTitleMotion.complete();
    applyEntryMainOpacity();
    if (skipped) {
      logEntryMotionCompleted(reason);
    }
  }

  void logEntryMotionCompleted(String reason) {
    if (entryTitleCompletionLogged) {
      return;
    }
    entryTitleCompletionLogged = true;
    session().logUiSummary("entryCrossfade=complete source=" + reason);
  }

  void applyEntryMainOpacity() {
    float opacity = entryMainAlpha();
    for (WorkstationRegion region : workstationRegions.values()) {
      for (UIComponentAPI host : region.hosts) {
        applyHostOpacity(host, opacity);
      }
    }
  }

  static void applyHostOpacity(UIComponentAPI host, float opacity) {
    if (host != null && Math.abs(host.getOpacity() - opacity) > 0.002f) {
      host.setOpacity(opacity);
    }
  }

  void handleUiRenderFailure(String operation, Throwable failure) {
    if (uiRenderFailureLogged) {
      return;
    }
    uiRenderFailureLogged = true;
    session().workstationRebuildPending = true;
    completeEntryMotion("render-fallback");
    try {
      session().logUiWarning("render lifecycle failed operation=" + operation, failure);
    } catch (RuntimeException | LinkageError loggingFailure) {
      return;
    }
  }

  /** 对话框关闭后立即断开引擎面板树引用，阻止隐藏控件继续保留输入、绘制和内存。 */
  void releaseWorkstationReferences() {
    if (!session().performanceReportWritten && !session().performanceSessionId.isEmpty()) {
      session().performanceReportWritten = true;
      Optional<String> report =
          RuntimePerformanceTelemetryV1.writeReport(
              session().campaignDiagnostics, session().performanceSessionId);
      if (report.isPresent()) {
        session().logUiSummary("performanceReport=" + report.get());
      }
    }
    session().nativeWorkstation = false;
    session().workstationRebuildPending = false;
    session().campaignPauseIntent = null;
    workstationRoot = null;
    workstationContent = null;
    workstationLayout = null;
    workstationInspectorBounds = null;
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
    clearWorkstationNavigationView();
    clearContextHeaderView();
    clearReadOnlyDataView();
    clearStaleInspectorView();
    clearTradingInspectorView();
    clearMarketScreenerView();
    clearPriceChartView();
    session().marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
    session().marketScreenerPage = 0;
    session().marketSectorFilter = null;
    workstationPosition = null;
    quotePanelState = null;
    sectorBreadthTickerSnapshot = null;
    sectorBreadthTickerPages = Collections.emptyList();
    sectorBreadthTickerPage = 0;
    sectorBreadthTickerRotateNanos = 0L;
    entryTitleMotion = null;
    entryTitleOverlay = null;
    entryTitleUiRoot = null;
    entryTitleViewport = null;
    entryTitleCompletionLogged = false;
    chartReadoutLabel = null;
    chartAxisLabels = Collections.emptyList();
    chartPriceAxisLabels = Collections.emptyList();
    workstationChartDrawCache.clear();
    session().businessTitleSnapshot = null;
    session().businessTitleCache.clear();
    chartIndicatorLegendLabel = null;
    workstationRegions.clear();
    positionHitRouter.clearAll();
    workstationMarketButtons.clear();
    clearMarketWatchToggleView();
    workstationMarketButtonTexts.clear();
    workstationMarketNameLabels.clear();
    workstationMarketChangeLabels.clear();
    workstationMarketContent = null;
    workstationCallbacks = null;
    session().selectedCatalogCompanyId = null;
    companyCatalogMigrationModalHost = null;
    companyCatalogMigrationUiRoot = null;
    session().companyCatalogMigrationModalOpen = false;
    session().companyCatalogMigrationResult = null;
    numericInputModalHost = null;
    session().numericInputTarget = null;
    session().numericInputDraft = "";
    session().numericInputError = null;
    session().ticketAutoBatch = true;
    exitPlanModalHost = null;
    exitPlanUiRoot = null;
    exitPlanPanelView = null;
    session().exitPlanModalOpen = false;
    session().exitPlanMode = ExitPlanMode.TAKE_PROFIT;
    session().exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;
    session().exitPlanPriceDraft = "";
    session().exitPlanPercentDraft = "10";
    session().exitPlanQuantityPercentage =
        TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT;
    session().exitPlanTrailingDistanceBps = 500;
    session().exitPlanError = null;
    numericInputUiRoot = null;
    numericInputView = null;
    session().runtimeSnapshot = Optional.empty();
    session().displayRuntimeSnapshot = Optional.empty();
    session().lastRuntimeFailureCode = null;
    session().renderedRuntime = Optional.empty();
    session().displayRuntime = Optional.empty();
    session().committedRuntimeRevision = null;
    session().riskProjectionSnapshot = null;
    session().riskProjectionRuntime = null;
    session().riskProjectionInstrumentId = null;
    session().riskProjectionCache = null;
    session().riskTimelineSnapshot = null;
    session().riskTimelineCache = null;
    session().instrumentMetadataSnapshot = null;
    session().instrumentMetadataRuntime = null;
    session().companyByInstrumentId = Collections.emptyMap();
    session().companyFinancialProjectionClassificationHash = null;
    session().companyFinancialProjectionDay = Long.MIN_VALUE;
    session().companyFinancialProjectionCatalogMode = false;
    session().companyFinancialProjectionByInstrument = Collections.emptyMap();
    session().companyDisruptionProjectionByInstrument = Collections.emptyMap();
    session().clearCompanyValuationCache();
    session().companyNewsArchiveSnapshot = null;
    session().companyNewsArchiveRuntime = null;
    session().companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
    session().chartProjectionSnapshot = null;
    session().chartHistorySnapshot = null;
    session().chartHistoryInstrumentId = null;
    session().chartHistoryCache = Collections.emptyList();
    session().directPriceHistorySnapshot = null;
    session().directPriceHistoryInstrumentId = null;
    session().directPriceHistoryCache = Collections.emptyList();
    session().periodReturnCachePeriod = null;
    session().periodReturnCacheRuntime = null;
    session().periodReturnCacheDay = Long.MIN_VALUE;
    session().periodReturnSummaries = Collections.emptyMap();
    session().chartProjectionInstrumentId = null;
    session().chartProjectionPeriod = null;
    session().chartProjectionCache = Collections.emptyList();
    session().clearChartHotpathCaches();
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
    session().snapshot = Optional.empty();
    activeWorkstationRegion = null;
    session().marketPage = 0;
    session().marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
    session().marketScreenerPage = 0;
    session().marketSectorFilter = null;
    session().companyListPage = 0;
    session().marketGroupByFaction = false;
    session().companySearchState = new CompanySearchStateV1();
    session().companyFactionFilterId = null;
    session().companyIndustryFilterId = null;
    session().companyStatusFilter = null;
    session().orderFilter = OrderFilter.ALL;
    session().terminalOrderHistory = false;
    session().selectedOrderId = null;
    session().accountActivityMode = AccountActivityMode.LEDGER;
    session().accountActivityPage = 0;
    session().uiRuntimeLog.flush();
    session().uiRuntimeLog.resetSessionBuffer();
    session().campaignDiagnostics = null;
  }

  StarsectorUiRenderContext renderContext(float alphaMult) {
    return new StarsectorUiRenderContext(workstationPosition, alphaMult, UiTheme.defaults());
  }

  void updateHoveredWorkstationRegion() {
    if (session().numericInputTarget != null
        || workstationPosition == null
        || workstationLayout == null
        || workstationClosing) {
      hoveredWorkstationRegion = null;
      applyHoveredHeaderSlot(TradingWorkstationHeaderLayoutV1.SlotV1.NONE);
      return;
    }
    float localX = Mouse.getX() - workstationPosition.getX();
    float localY = workstationPosition.getY() + workstationPosition.getHeight() - Mouse.getY();
    WorkstationRegionId next = null;
    if (workstationInspectorBounds != null
        && workstationInspectorVisible()
        && contains(workstationInspectorBounds, localX, localY)) {
      next = WorkstationRegionId.TICKET;
    } else {
      next = firstHoveredWorkstationRegion(localX, localY);
    }
    hoveredWorkstationRegion = next;
    TradingWorkstationHeaderLayoutV1.SlotV1 nextSlot =
        next == WorkstationRegionId.HEADER && workstationHeaderLayout != null
            ? workstationHeaderLayout.slotAt(localX, localY)
            : TradingWorkstationHeaderLayoutV1.SlotV1.NONE;
    applyHoveredHeaderSlot(nextSlot);
  }

  WorkstationRegionId firstHoveredWorkstationRegion(float localX, float localY) {
    WorkstationRegionId region =
        containedWorkstationRegion(WorkstationRegionId.CHART, localX, localY);
    if (region != null) {
      return region;
    }
    region = containedWorkstationRegion(WorkstationRegionId.QUOTE, localX, localY);
    if (region != null) {
      return region;
    }
    region = containedWorkstationRegion(WorkstationRegionId.MARKET, localX, localY);
    if (region != null) {
      return region;
    }
    region = containedWorkstationRegion(WorkstationRegionId.TICKET, localX, localY);
    if (region != null) {
      return region;
    }
    return containedWorkstationRegion(WorkstationRegionId.HEADER, localX, localY);
  }

  WorkstationRegionId containedWorkstationRegion(
      WorkstationRegionId id, float localX, float localY) {
    TradingWorkstationLayoutV1.Bounds bounds = workstationRegionBounds(id);
    return bounds != null
            && bounds.width() > 0f
            && bounds.height() > 0f
            && contains(bounds, localX, localY)
        ? id
        : null;
  }

  void applyHoveredHeaderSlot(TradingWorkstationHeaderLayoutV1.SlotV1 nextSlot) {
    if (Objects.equals(hoveredHeaderSlot, nextSlot)) {
      return;
    }
    hoveredHeaderSlot = nextSlot;
    if (workstationHeaderView != null && workstationHeaderView.setHoveredSlot(nextSlot)) {
      workstationHeaderLayoutDirty = true;
    }
  }

  boolean workstationInspectorVisible() {
    return workstationShowInspector
        && workstationInspectorBounds != null
        && session().workstationInspectorOpen;
  }

  TradingWorkstationLayoutV1.Bounds workstationRegionBounds(WorkstationRegionId id) {
    if (workstationLayout == null || id == null) {
      return null;
    }
    switch (id) {
      case HEADER:
        return workstationLayout.header();
      case MARKET:
        return workstationLayout.marketWatch();
      case QUOTE:
        return workstationLayout.quote();
      case CHART:
        return workstationLayout.chart();
      case TICKET:
        return workstationInspectorBounds;
      default:
        return null;
    }
  }

  static boolean contains(TradingWorkstationLayoutV1.Bounds bounds, float localX, float localY) {
    return localX >= bounds.x()
        && localX <= bounds.right()
        && localY >= bounds.y()
        && localY <= bounds.bottom();
  }

  /** 当前页面 registered 的舷窗洞；仅当测量来源工作区仍是当前页面时生效。 */
  UiRect activeWorkstationPorthole() {
    if (workstationLayout == null
        || workstationPortholeWorkspace == null
        || session().navigation == null
        || session().navigation.current() != workstationPortholeWorkspace
        || !workstationPortholeBounds.isPositive()) {
      return UiRect.EMPTY;
    }
    return workstationPortholeBounds;
  }

  /**
   * 记录由 retained 内容真实测量得到的舷窗洞（内容视图局部坐标，转换为工作站局部坐标）。
   *
   * <p>内容填满时传入空矩形即清除，不存在写死的舷窗坐标。
   */
  void setWorkstationPorthole(WorkspaceId workspace, UiRect localBounds) {
    if (workspace == null) {
      return;
    }
    if (workspace != workstationPortholeWorkspace) {
      workstationPortholeWorkspace = workspace;
      workstationPortholeBounds = UiRect.EMPTY;
    }
    if (localBounds == null || !localBounds.isPositive() || workstationLayout == null) {
      workstationPortholeBounds = UiRect.EMPTY;
      return;
    }
    TradingWorkstationLayoutV1.Bounds chart = workstationLayout.chart();
    workstationPortholeBounds =
        UiRect.hostBounds(
            chart.x() + localBounds.x(),
            chart.y() + localBounds.y(),
            localBounds.width(),
            localBounds.height());
  }

  /** 右侧面板的舷窗洞；仅当测量来源仍是当前页面且检查器可见时生效。 */
  UiRect activeWorkstationInspectorPorthole() {
    if (workstationLayout == null
        || !workstationShowInspector
        || workstationInspectorBounds == null
        || workstationInspectorPortholeWorkspace == null
        || session().navigation == null
        || session().navigation.current() != workstationInspectorPortholeWorkspace
        || !workstationInspectorPortholeBounds.isPositive()) {
      return UiRect.EMPTY;
    }
    return workstationInspectorPortholeBounds;
  }

  /** 记录右侧票据/侧栏 retained 内容测量出的舷窗洞（转换为工作站局部坐标）。 */
  void setWorkstationInspectorPorthole(WorkspaceId workspace, UiRect localBounds) {
    if (workspace == null) {
      return;
    }
    if (workspace != workstationInspectorPortholeWorkspace) {
      workstationInspectorPortholeWorkspace = workspace;
      workstationInspectorPortholeBounds = UiRect.EMPTY;
    }
    if (localBounds == null || !localBounds.isPositive() || workstationInspectorBounds == null) {
      workstationInspectorPortholeBounds = UiRect.EMPTY;
      return;
    }
    TradingWorkstationLayoutV1.Bounds inspector = workstationInspectorBounds;
    workstationInspectorPortholeBounds =
        UiRect.hostBounds(
            inspector.x() + localBounds.x(),
            inspector.y() + localBounds.y(),
            localBounds.width(),
            localBounds.height());
  }

  /** 左栏列表的舷窗洞；仅当测量来源仍是当前页面且左栏存在时生效。 */
  UiRect activeWorkstationRailPorthole() {
    if (workstationLayout == null
        || workstationRailPortholeWorkspace == null
        || session().navigation == null
        || session().navigation.current() != workstationRailPortholeWorkspace
        || !workstationRailPortholeBounds.isPositive()
        || workstationLayout.marketWatch().width() <= 0f) {
      return UiRect.EMPTY;
    }
    return workstationRailPortholeBounds;
  }

  /** 记录左栏 retained 列表测量出的舷窗洞（转换为工作站局部坐标）。 */
  void setWorkstationRailPorthole(WorkspaceId workspace, UiRect localBounds) {
    if (workspace == null) {
      return;
    }
    if (workspace != workstationRailPortholeWorkspace) {
      workstationRailPortholeWorkspace = workspace;
      workstationRailPortholeBounds = UiRect.EMPTY;
    }
    TradingWorkstationLayoutV1.Bounds rail =
        workstationLayout == null ? null : workstationLayout.marketWatch();
    if (localBounds == null || !localBounds.isPositive() || rail == null || rail.width() <= 0f) {
      workstationRailPortholeBounds = UiRect.EMPTY;
      return;
    }
    workstationRailPortholeBounds =
        UiRect.hostBounds(
            rail.x() + localBounds.x(),
            rail.y() + localBounds.y(),
            localBounds.width(),
            localBounds.height());
  }

  /** 在 GL 中按工作站局部坐标填充一个屏幕矩形。 */
  void drawLocalRect(
      Color color, float localX, float localY, float width, float height, float alpha) {
    if (width <= 0f || height <= 0f || !(alpha > 0f)) {
      return;
    }
    drawRoundedScreenShape(
        color,
        workstationPosition.getX() + localX,
        workstationPosition.getY() + workstationPosition.getHeight() - localY,
        width,
        height,
        0f,
        clamp01(alpha),
        clamp01(alpha),
        true,
        1f);
  }

  /** 在 GL 中按工作站局部坐标填充圆角矩形。 */
  void drawRoundedLocalRect(
      Color color,
      float localX,
      float localY,
      float width,
      float height,
      float radius,
      float alpha) {
    if (width <= 0f || height <= 0f || !(alpha > 0f)) {
      return;
    }
    drawRoundedScreenShape(
        color,
        workstationPosition.getX() + localX,
        workstationPosition.getY() + workstationPosition.getHeight() - localY,
        width,
        height,
        radius,
        clamp01(alpha),
        clamp01(alpha),
        true,
        1f);
  }

  /** 在 GL 中按工作站局部坐标描边圆角矩形。 */
  void drawRoundedLocalOutline(
      Color color,
      float localX,
      float localY,
      float width,
      float height,
      float radius,
      float alpha,
      float lineWidth) {
    if (width <= 0f || height <= 0f || !(alpha > 0f) || !(lineWidth > 0f)) {
      return;
    }
    drawRoundedScreenShape(
        color,
        workstationPosition.getX() + localX,
        workstationPosition.getY() + workstationPosition.getHeight() - localY,
        width,
        height,
        radius,
        clamp01(alpha),
        clamp01(alpha),
        false,
        lineWidth);
  }

  /**
   * 填充带单个圆角舷窗开口的面板。
   *
   * <p>按开口上下边界直接切成三条带，开口内不写入任何像素，底层 Campaign 星图保持可见。该路径每帧执行，使用固定 顺序绘制，不创建边界集合或临时排序。
   */
  void drawRoundedLocalWithHole(
      Color color,
      float x,
      float y,
      float width,
      float height,
      float radius,
      float alpha,
      UiRect hole) {
    float strength = clamp01(alpha);
    if (width <= 0f || height <= 0f || !(strength > 0f)) {
      return;
    }
    if (hole == null
        || !hole.isPositive()
        || hole.x() < x + 1f
        || hole.right() > x + width - 1f
        || hole.y() < y + 1f
        || hole.bottom() > y + height - 1f) {
      drawRoundedLocalRect(color, x, y, width, height, radius, strength);
      return;
    }
    float effectiveRadius = Math.max(0f, Math.min(radius, Math.min(width, height) * 0.5f));
    float topHeight = hole.y() - y;
    if (topHeight > 0.01f) {
      drawRoundedLocalRect(color, x, y, width, topHeight, effectiveRadius, strength);
      if (topHeight > effectiveRadius) {
        float squareHeight = Math.min(effectiveRadius, topHeight);
        drawLocalRect(color, x, hole.y() - squareHeight, width, squareHeight, strength);
      }
    }
    float holeHeight = hole.bottom() - hole.y();
    if (holeHeight > 0.01f) {
      if (hole.x() > x) {
        drawLocalRect(color, x, hole.y(), hole.x() - x, holeHeight, strength);
      }
      if (hole.right() < x + width) {
        drawLocalRect(
            color, hole.right(), hole.y(), x + width - hole.right(), holeHeight, strength);
      }
    }
    float bottomHeight = y + height - hole.bottom();
    if (bottomHeight > 0.01f) {
      drawRoundedLocalRect(color, x, hole.bottom(), width, bottomHeight, effectiveRadius, strength);
      if (bottomHeight > effectiveRadius) {
        float squareHeight = Math.min(effectiveRadius, bottomHeight);
        drawLocalRect(color, x, hole.bottom(), width, squareHeight, strength);
      }
    }
    fillRoundedHoleCornerPockets(color, hole, strength);
  }

  /**
   * 把方形挖洞的四角补回成与舷窗开口同半径的圆角外沿。
   *
   * <p>金属边带覆盖开口半径以外的圆角环；若只挖方孔，方角会从圆环外露出一块透明地图。 这里以方孔角点 为扇心，沿同心圆弧逐段三角扇填充，内缘精确贴合开口弧，不再向开口内溢出。
   */
  void fillRoundedHoleCornerPockets(Color color, UiRect hole, float strength) {
    if (hole == null || !(strength > 0f)) {
      return;
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    setFillColor(color, clamp01(strength));
    try {
      float radius =
          Math.max(
              4f,
              Math.min(
                  TradingWorkstationPortholeV1.OPENING_RADIUS,
                  Math.min(hole.width(), hole.height()) * 0.5f - 2f));
      if (radius > 0.5f) {
        int segments = Math.max(12, Math.min(48, (int) Math.ceil(radius * 0.75f)));
        emitRoundedHoleCornerFan(hole, radius, segments, false, false);
        emitRoundedHoleCornerFan(hole, radius, segments, true, false);
        emitRoundedHoleCornerFan(hole, radius, segments, true, true);
        emitRoundedHoleCornerFan(hole, radius, segments, false, true);
      }
    } finally {
      GL11.glPopAttrib();
    }
  }

  void emitRoundedHoleCornerFan(
      UiRect hole, float radius, int segments, boolean right, boolean bottom) {
    float cornerX = right ? hole.right() : hole.x();
    float cornerY = bottom ? hole.bottom() : hole.y();
    float centerX = right ? hole.right() - radius : hole.x() + radius;
    float centerY = bottom ? hole.bottom() - radius : hole.y() + radius;
    double startAngle;
    double endAngle;
    if (!bottom && !right) {
      startAngle = -Math.PI * 0.5;
      endAngle = -Math.PI;
    } else if (!bottom) {
      startAngle = -Math.PI * 0.5;
      endAngle = 0.0;
    } else if (right) {
      startAngle = 0.0;
      endAngle = Math.PI * 0.5;
    } else {
      startAngle = Math.PI * 0.5;
      endAngle = Math.PI;
    }
    GL11.glBegin(GL11.GL_TRIANGLE_FAN);
    emitLocalVertex(cornerX, cornerY);
    for (int index = 0; index <= segments; index++) {
      double angle = startAngle + (endAngle - startAngle) * index / (double) segments;
      emitLocalVertex(
          centerX + (float) Math.cos(angle) * radius, centerY + (float) Math.sin(angle) * radius);
    }
    GL11.glEnd();
  }

  void emitLocalVertex(float localX, float localY) {
    GL11.glVertex2f(
        workstationPosition.getX() + localX,
        workstationPosition.getY() + workstationPosition.getHeight() - localY);
  }

  /** 飞船舷窗：共享外框玻璃已在底层呼吸，这里只画金属边带、密封圈、内缘流光与四角铆钉。 */
  void drawWorkstationPortholeFrame(UiRect hole, float alpha, long animationTimeNanos) {
    if (hole == null || !hole.isPositive()) {
      return;
    }
    float strength = clamp01(alpha);
    float band = TradingWorkstationPortholeV1.FRAME_BAND;
    float radius =
        Math.max(
            4f,
            Math.min(
                TradingWorkstationPortholeV1.OPENING_RADIUS,
                Math.min(hole.width(), hole.height()) * 0.5f - 2f));
    float rimAlpha = TradingWorkstationPortholeV1.glassRimAlpha(animationTimeNanos);
    float glassInset = 4f;
    drawRoundedLocalOutline(
        WORKSTATION_PORTHOLE_EDGE_LIGHT,
        hole.x() + glassInset,
        hole.y() + glassInset,
        Math.max(1f, hole.width() - glassInset * 2f),
        Math.max(1f, hole.height() - glassInset * 2f),
        Math.max(1f, radius - glassInset),
        strength * rimAlpha,
        1.3f);
    // 用逐像素外扩的同心圆角描边组成弧形金属框带，圆角与开口同曲率，不覆盖开口内部。
    int steps = Math.max(1, Math.round(band));
    float stepWidth = band / steps;
    for (int step = 0; step < steps; step++) {
      float offset = (step + 0.5f) * stepWidth;
      drawRoundedLocalOutline(
          WORKSTATION_PORTHOLE_BAND_COLORS[
              Math.min(step, WORKSTATION_PORTHOLE_BAND_COLORS.length - 1)],
          hole.x() - offset,
          hole.y() - offset,
          hole.width() + offset * 2f,
          hole.height() + offset * 2f,
          radius + offset,
          strength * 0.96f,
          stepWidth + 0.15f);
    }
    float outer = TradingWorkstationPortholeV1.FRAME_OUTER_OFFSET;
    drawRoundedLocalOutline(
        WORKSTATION_PORTHOLE_OUTER,
        hole.x() - outer,
        hole.y() - outer,
        hole.width() + outer * 2f,
        hole.height() + outer * 2f,
        radius + outer,
        strength * 0.84f,
        1f);
    drawRoundedLocalOutline(
        WORKSTATION_PORTHOLE_INNER,
        hole.x() - 0.4f,
        hole.y() - 0.4f,
        hole.width() + 0.8f,
        hole.height() + 0.8f,
        radius,
        strength * 0.86f,
        1.8f);
    float inset = TradingWorkstationPortholeV1.FRAME_HIGHLIGHT_INSET;
    drawRoundedLocalOutline(
        Color.WHITE,
        hole.x() + inset,
        hole.y() + inset,
        Math.max(1f, hole.width() - inset * 2f),
        Math.max(1f, hole.height() - inset * 2f),
        Math.max(1f, radius - inset),
        strength * 0.55f,
        1f);
    float diag = (radius + band * 0.5f) * 0.70710678f;
    drawPortholeRivet(hole.x() + radius - diag, hole.y() + radius - diag, strength);
    drawPortholeRivet(hole.right() - radius + diag, hole.y() + radius - diag, strength);
    drawPortholeRivet(hole.x() + radius - diag, hole.bottom() - radius + diag, strength);
    drawPortholeRivet(hole.right() - radius + diag, hole.bottom() - radius + diag, strength);
  }

  void drawPortholeRivet(float centerX, float centerY, float strength) {
    drawRoundedLocalRect(
        WORKSTATION_PORTHOLE_RIVET, centerX - 2.2f, centerY - 2.2f, 4.4f, 4.4f, 2.2f, strength);
    drawRoundedLocalRect(
        WORKSTATION_PORTHOLE_RIVET_LIGHT,
        centerX - 1.4f,
        centerY - 1.4f,
        2.8f,
        2.8f,
        1.4f,
        strength);
  }

  /** 用圆角玻璃底板填充数据面板，并在顶部到底部之间做轻微明度渐变。 */
  void drawRoundedBounds(
      Color color, TradingWorkstationLayoutV1.Bounds bounds, float alpha, float radius) {
    drawRoundedBounds(color, bounds, alpha, radius, true);
  }

  /** 顶部四个组件共享圆角玻璃几何，但各自底板、hover 和轮廓独立。 */
  void drawHeaderSegments(float alpha) {
    if (workstationHeaderLayout == null) {
      return;
    }
    drawHeaderSegment(
        workstationHeaderLayout.navigation(),
        WORKSTATION_NAV,
        TradingWorkstationSurfaceV1.HEADER_NAVIGATION * alpha);
    drawHeaderSegment(
        workstationHeaderLayout.time(),
        WORKSTATION_HEADER,
        TradingWorkstationSurfaceV1.HEADER_TIME * alpha);
    drawHeaderSegment(
        workstationHeaderLayout.account(),
        WORKSTATION_HEADER,
        TradingWorkstationSurfaceV1.HEADER_ACCOUNT * alpha);
    drawHeaderSegment(
        workstationHeaderLayout.close(),
        WORKSTATION_PANEL_ALT,
        TradingWorkstationSurfaceV1.HEADER_CLOSE * alpha);
  }

  void drawHeaderSegment(TradingWorkstationLayoutV1.Bounds bounds, Color fill, float alpha) {
    drawRoundedHeaderFill(fill, bounds, clamp01(alpha));
    drawWorkstationGlassRim(bounds, alpha, TradingWorkstationChromeV1.HEADER_RADIUS, 0.82f);
  }

  /** 四段命令栏各自绘制独立圆角玻璃底板，段间缝隙保持透明。 */
  void drawRoundedHeaderFill(Color color, TradingWorkstationLayoutV1.Bounds bounds, float alpha) {
    if (bounds.width() <= 0f || bounds.height() <= 0f) {
      return;
    }
    float x = workstationPosition.getX() + bounds.x();
    float top = workstationPosition.getY() + workstationPosition.getHeight() - bounds.y();
    drawRoundedScreenShape(
        color,
        x,
        top,
        bounds.width(),
        bounds.height(),
        TradingWorkstationChromeV1.HEADER_RADIUS,
        clamp01(TradingWorkstationSurfaceV1.headerTopAlpha(alpha)),
        clamp01(alpha),
        true,
        1f);
  }

  /** 覆盖式详情必须完全截断底层文字和装饰，不参与渐变。 */
  void drawRoundedSolidBounds(
      Color color, TradingWorkstationLayoutV1.Bounds bounds, float alpha, float radius) {
    drawRoundedBounds(color, bounds, alpha, radius, false);
  }

  void drawRoundedBounds(
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      boolean gradient) {
    if (bounds.width() <= 0f || bounds.height() <= 0f) {
      return;
    }
    float x = workstationPosition.getX() + bounds.x();
    float top = workstationPosition.getY() + workstationPosition.getHeight() - bounds.y();
    float topAlpha =
        gradient ? clamp01(TradingWorkstationSurfaceV1.panelTopAlpha(alpha)) : clamp01(alpha);
    float bottomAlpha =
        gradient
            ? clamp01(alpha * TradingWorkstationSurfaceV1.PANEL_BOTTOM_FACTOR)
            : clamp01(alpha);
    drawRoundedScreenShape(
        color, x, top, bounds.width(), bounds.height(), radius, topAlpha, bottomAlpha, true, 1f);
  }

  /** 在屏幕坐标中绘制共享圆角面板；GL 三角扇与预览 RoundRectangle 共享同一半径 token。 */
  static void drawRoundedScreenShape(
      Color color,
      float left,
      float top,
      float width,
      float height,
      float requestedRadius,
      float topAlpha,
      float bottomAlpha,
      boolean fill,
      float lineWidth) {
    if (width <= 0f || height <= 0f) {
      return;
    }
    float right = left + width;
    float bottom = top - height;
    float radius = Math.max(0f, Math.min(requestedRadius, Math.min(width, height) * 0.5f));
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT | GL11.GL_LIGHTING_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    if (fill) {
      GL11.glShadeModel(GL11.GL_SMOOTH);
      GL11.glBegin(GL11.GL_TRIANGLE_FAN);
      setFillColor(color, (topAlpha + bottomAlpha) * 0.5f);
      GL11.glVertex2f((left + right) * 0.5f, (top + bottom) * 0.5f);
    } else {
      setFillColor(color, topAlpha);
      GL11.glEnable(GL11.GL_LINE_SMOOTH);
      GL11.glHint(GL11.GL_LINE_SMOOTH_HINT, GL11.GL_NICEST);
      GL11.glLineWidth(runtimeLineWidth(lineWidth));
      GL11.glBegin(GL11.GL_LINE_LOOP);
    }
    if (radius <= 0.5f) {
      emitRoundedVertex(left, top, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedVertex(right, top, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedVertex(right, bottom, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedVertex(left, bottom, top, bottom, color, topAlpha, bottomAlpha, fill);
      if (fill) {
        // GL_TRIANGLE_FAN 不会自动闭合；缺少这条收尾边会把矩形左半剖成三角形透明缺口。
        emitRoundedVertex(left, top, top, bottom, color, topAlpha, bottomAlpha, true);
      }
    } else {
      emitRoundedVertex(left + radius, top, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedVertex(right - radius, top, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedArc(
          right - radius,
          top - radius,
          radius,
          Math.PI * 0.5,
          -Math.PI * 0.5,
          top,
          bottom,
          color,
          topAlpha,
          bottomAlpha,
          fill);
      emitRoundedVertex(right, bottom + radius, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedArc(
          right - radius,
          bottom + radius,
          radius,
          0.0,
          -Math.PI * 0.5,
          top,
          bottom,
          color,
          topAlpha,
          bottomAlpha,
          fill);
      emitRoundedVertex(left + radius, bottom, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedArc(
          left + radius,
          bottom + radius,
          radius,
          -Math.PI * 0.5,
          -Math.PI * 0.5,
          top,
          bottom,
          color,
          topAlpha,
          bottomAlpha,
          fill);
      emitRoundedVertex(left, top - radius, top, bottom, color, topAlpha, bottomAlpha, fill);
      emitRoundedArc(
          left + radius,
          top - radius,
          radius,
          Math.PI,
          -Math.PI * 0.5,
          top,
          bottom,
          color,
          topAlpha,
          bottomAlpha,
          fill);
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  static void emitRoundedArc(
      float centerX,
      float centerY,
      float radius,
      double startAngle,
      double sweep,
      float top,
      float bottom,
      Color color,
      float topAlpha,
      float bottomAlpha,
      boolean fill) {
    int steps = Math.max(16, Math.min(96, (int) Math.ceil(radius * 3f)));
    for (int step = 1; step <= steps; step++) {
      double angle = startAngle + sweep * step / (double) steps;
      emitRoundedVertex(
          centerX + (float) Math.cos(angle) * radius,
          centerY + (float) Math.sin(angle) * radius,
          top,
          bottom,
          color,
          topAlpha,
          bottomAlpha,
          fill);
    }
  }

  static void emitRoundedVertex(
      float x,
      float y,
      float top,
      float bottom,
      Color color,
      float topAlpha,
      float bottomAlpha,
      boolean fill) {
    if (fill) {
      setPanelVertex(x, y, top, bottom, color, topAlpha, bottomAlpha);
    } else {
      setFillColor(color, topAlpha);
      GL11.glVertex2f(x, y);
    }
  }

  static float runtimeLineWidth(float logicalWidth) {
    float scale = 1f;
    try {
      scale = Math.max(1f, Global.getSettings().getScreenScaleMult());
    } catch (RuntimeException | LinkageError ignored) {
      scale = 1f;
    }
    return Math.max(1f, logicalWidth * scale);
  }

  static void setPanelVertex(
      float x, float y, float top, float bottom, Color color, float topAlpha, float bottomAlpha) {
    float ratio = clamp01((top - y) / Math.max(1f, top - bottom));
    setFillColor(color, topAlpha + (bottomAlpha - topAlpha) * ratio);
    GL11.glVertex2f(x, y);
  }

  /** 仅在当前 hover 区域绘制共享强调段，不保留常驻装饰、ASCII 或旧轮廓层。 */
  void drawWorkstationHoverAccents(float alphaMult) {
    if (workstationLayout == null
        || workstationPosition == null
        || hoveredWorkstationRegion == null
        || hoveredWorkstationRegion == WorkstationRegionId.HEADER) {
      return;
    }
    TradingWorkstationLayoutV1.Bounds hoverBounds =
        workstationRegionBounds(hoveredWorkstationRegion);
    if (hoverBounds == null) {
      return;
    }
    if (hoverAccentRegion != hoveredWorkstationRegion || hoverAccentBounds != hoverBounds) {
      hoverAccentRegion = hoveredWorkstationRegion;
      hoverAccentBounds = hoverBounds;
      hoverAccentSegments = TradingWorkstationChromeV1.hoverAccentSegments(hoverBounds);
    }
    float hostX = workstationPosition.getX();
    float hostTop = workstationPosition.getY() + workstationPosition.getHeight();
    drawHoveredPanelAccents(hostX, hostTop, hoverAccentSegments, clamp01(alphaMult));
  }

  /** 悬浮区域使用共享的圆角强调段，不把相邻面板连成一整块。 */
  void drawHoveredPanelAccents(
      float hostX,
      float hostTop,
      List<TradingWorkstationChromeV1.SegmentV1> segments,
      float alpha) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glLineWidth(runtimeLineWidth(1.25f));
    GL11.glBegin(GL11.GL_LINES);
    for (TradingWorkstationChromeV1.SegmentV1 segment : segments) {
      setLineColor(chromeToneColor(segment.tone()), clamp01(alpha * segment.alpha()));
      GL11.glVertex2f(hostX + segment.x1(), hostTop - segment.y1());
      GL11.glVertex2f(hostX + segment.x2(), hostTop - segment.y2());
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  static Color chromeToneColor(TradingWorkstationChromeV1.Tone tone) {
    switch (tone) {
      case ACCENT:
        return WORKSTATION_ACCENT;
      case INFO:
        return WORKSTATION_INFO;
      case WARM:
        return WORKSTATION_WARM;
      case EDGE:
      default:
        return WORKSTATION_EDGE;
    }
  }

  static void setLineColor(Color color, float alphaMult) {
    setFillColor(color, alphaMult);
  }

  static void setFillColor(Color color, float alphaMult) {
    GL11.glColor4f(
        color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, clamp01(alphaMult));
  }

  static float clamp01(float value) {
    return Math.max(0f, Math.min(1f, value));
  }

  @Override
  public void processInput(List<InputEventAPI> events) {
    if (workstationClosing || events == null || events.isEmpty()) {
      return;
    }
    for (InputEventAPI event : events) {
      if (event != null && (event.isLMBDownEvent() || event.isLMBUpEvent())) {
        pointerReleaseGraceStartedNanos = Long.MIN_VALUE;
        break;
      }
    }
    if (entryTitleMotionActive()) {
      completeEntryMotion("input");
      for (InputEventAPI event : events) {
        if (event != null && !event.isConsumed()) {
          event.consume();
        }
      }
      return;
    }
    boolean modalInputActiveAtStart = modalOverlayOpen();
    try {
      processInputEvents(events);
    } catch (RuntimeException | LinkageError failure) {
      recoverFromUiFailure("process-input", failure);
    } finally {
      if (modalInputActiveAtStart
          || session().companyCatalogMigrationModalOpen
          || session().numericInputTarget != null
          || session().exitPlanModalOpen) {
        ModalInputCaptureV1.captureResidual(events);
      }
    }
  }

  void drawWorkstationChart(float alphaMult) {
    if (!session().isCommodityWorkspaceActive()
        || !session().workstationChartVisible
        || workstationPosition == null
        || (!session().displaySnapshot().isPresent() && !session().isCommodityWorkspaceActive())
        || session().workstationChartInstrumentId == null) {
      workstationChartDrawCache.clear();
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = session().currentChartCandles();
    if (allCandles.isEmpty()) {
      workstationChartDrawCache.clear();
      return;
    }
    session().ensureChartViewport(session().workstationChartInstrumentId, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session().visibleChartCandles(allCandles);
    if (visibleCandles.isEmpty()) {
      workstationChartDrawCache.clear();
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 selectedQuote = session().selectedCommodityQuoteOrNull();
    long chartTick = selectedQuote == null ? -1L : selectedQuote.tick();
    if (allCandles.size() != lastLoggedChartPointCount
        || chartTick != lastLoggedChartTick
        || !session().workstationChartInstrumentId.equals(lastLoggedChartInstrumentId)) {
      lastLoggedChartPointCount = allCandles.size();
      lastLoggedChartTick = chartTick;
      lastLoggedChartInstrumentId = session().workstationChartInstrumentId;
      session()
          .logUiDetailed(
              "chart instrument="
                  + session().instrumentSectorCode(session().workstationChartInstrumentId)
                  + " tick="
                  + chartTick
                  + " points="
                  + allCandles.size()
                  + " mode="
                  + session().chartMode);
    }
    ChartFrameGeometryV1 geometry =
        workstationChartDrawCache.frameGeometry(
            workstationPosition.getX(),
            workstationPosition.getY(),
            workstationPosition.getWidth(),
            workstationPosition.getHeight(),
            workstationChartX,
            workstationChartY,
            session().workstationChartWidth,
            workstationChartHeight,
            !session().isCommodityWorkspaceActive()
                && session().chartIndicator != PriceChartIndicatorV1.NONE,
            !session().isCommodityWorkspaceActive() && session().chartVolumeVisible);
    if (geometry == null) {
      return;
    }
    lastChartDrawX = geometry.absoluteX;
    lastChartDrawBottom = geometry.chartPlotBottom;
    lastChartDrawWidth = geometry.chartWidth;
    lastChartDrawHeight = geometry.chartTop - geometry.chartPlotBottom;
    PriceChartRenderSeriesV1 renderSeries = session().chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 priceRange = session().chartPriceRange(renderSeries);
    WorkstationChartPlanV1 plan =
        workstationChartDrawCache.plan(
            allCandles,
            visibleCandles,
            session().chartViewport,
            renderSeries,
            session().chartPriceViewport,
            priceRange,
            session().workstationChartInstrumentId,
            session().chartMode,
            session().chartIndicator,
            geometry,
            session().directionUp.getRGB(),
            session().directionDown.getRGB());
    if (plan == null) {
      return;
    }
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT | GL11.GL_SCISSOR_BIT);
    GL11.glEnable(GL11.GL_SCISSOR_TEST);
    GL11.glScissor(
        geometry.scissorX, geometry.scissorY, geometry.scissorWidth, geometry.scissorHeight);
    plan.paint(GL_WORKSTATION_CHART_PAINT_TARGET, alphaMult);
    if (!session().isCommodityWorkspaceActive() && session().displaySnapshot().isPresent()) {
      drawChartEventMarkers(
          session().displaySnapshot().get(),
          session().workstationChartInstrumentId,
          session().chartViewport.startIndex(),
          session().chartViewport.endExclusive(),
          visibleCandles,
          geometry.absoluteX,
          geometry.chartPlotBottom,
          geometry.chartTop,
          geometry.chartWidth,
          plan.rangeMinimum,
          plan.rangeSpan,
          alphaMult);
      drawChartOverlays(
          session().displaySnapshot().get(),
          session().workstationChartInstrumentId,
          chartTick,
          visibleCandles,
          geometry.absoluteX,
          geometry.chartPlotBottom,
          geometry.chartWidth,
          geometry.chartTop - geometry.chartPlotBottom,
          plan.rangeMinimum,
          plan.rangeSpan,
          alphaMult);
    }
    WorkstationChartCursorPlanV1 cursor =
        workstationChartDrawCache.cursor(
            plan,
            session().chartCrosshairVisible,
            session().chartCrosshairX,
            session().chartCrosshairY);
    if (cursor != null) {
      cursor.paint(GL_WORKSTATION_CHART_PAINT_TARGET, alphaMult);
    }
    if (geometry.indicatorHeight > 0f) {
      drawTechnicalIndicator(
          renderSeries,
          session().chartIndicator,
          geometry.absoluteX,
          geometry.chartBottom,
          geometry.chartWidth,
          geometry.indicatorHeight,
          session().chartViewport.startIndex(),
          session().chartViewport.visiblePointCount(),
          alphaMult);
    }
    if (geometry.volumeHeight > 0f) {
      drawMarketActivityVolume(
          visibleCandles,
          geometry.absoluteX,
          geometry.volumeBottom,
          geometry.chartWidth,
          geometry.volumeHeight,
          alphaMult);
    }
    GL11.glDisable(GL11.GL_SCISSOR_TEST);
    GL11.glPopAttrib();
  }

  static void drawCandleChart(
      WorkstationChartPlanV1 plan, WorkstationChartPaintTargetV1 target, float alphaMult) {
    target.drawChartCandles(plan, alphaMult);
  }

  /** 绘制模型市场活动量柱；量纲只用于图表比较，不能反向解释为可成交深度。 */
  void drawMarketActivityVolume(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      float alphaMult) {
    long maximum = 0L;
    for (PriceChartProjectedSeriesV1.CandleV1 candle : candles) {
      maximum = Math.max(maximum, candle.volumeUnits());
    }
    if (maximum <= 0L) {
      return;
    }
    float spacing = PriceChartBarGeometryV1.spacing(chartWidth, candles.size());
    float plotStart = chartX;
    float barWidth = PriceChartBarGeometryV1.volumeBarWidth(spacing);
    drawLine(chartX, chartBottom, chartX + chartWidth, chartBottom, WORKSTATION_GRID, alphaMult);
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glBegin(GL11.GL_QUADS);
    for (int direction : CANDLE_BATCH_DIRECTIONS) {
      Color color = directionColor(direction);
      GL11.glColor4f(
          color.getRed() / 255f,
          color.getGreen() / 255f,
          color.getBlue() / 255f,
          alphaMult * 0.72f);
      for (int index = 0; index < candles.size(); index++) {
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        if (candle.volumeUnits() <= 0L || candleDirection(candles, index) != direction) {
          continue;
        }
        float x = PriceChartBarGeometryV1.centerX(plotStart, chartWidth, candles.size(), index);
        float barHeight = Math.max(1f, chartHeight * candle.volumeUnits() / (float) maximum);
        GL11.glVertex2f(x - barWidth / 2f, chartBottom);
        GL11.glVertex2f(x + barWidth / 2f, chartBottom);
        GL11.glVertex2f(x + barWidth / 2f, chartBottom + barHeight);
        GL11.glVertex2f(x - barWidth / 2f, chartBottom + barHeight);
      }
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  /** 蜡烛实体为十字且开盘等于收盘时，使用相对上一收盘的日间方向着色。 该方向不修改 OHLC，只为真实日间变化提供可辨认的涨跌语义。 */
  static int candleDirection(List<PriceChartProjectedSeriesV1.CandleV1> candles, int index) {
    PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
    int direct = Long.compare(candle.close(), candle.open());
    if (direct != 0 || index <= 0) {
      return direct;
    }
    return Long.compare(candle.close(), candles.get(index - 1).close());
  }

  static void drawMovingAverageChart(
      WorkstationChartPlanV1 plan, WorkstationChartPaintTargetV1 target, float alphaMult) {
    target.drawChartMovingAverage(plan.movingAverage5, alphaMult);
    target.drawChartMovingAverage(plan.movingAverage10, alphaMult);
    target.drawChartMovingAverage(plan.movingAverage20, alphaMult);
  }

  /** 按蜡烛索引顺序预计算一个方向的影线与实体顶点，稳态不再逐蜡烛计算坐标。 */
  static WorkstationCandleGeometryV1 buildWorkstationCandleGeometry(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      int direction,
      float absoluteX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      long minimum,
      long span) {
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles = candles;
    float spacing = PriceChartBarGeometryV1.spacing(chartWidth, candles.size());
    float bodyWidth = PriceChartBarGeometryV1.candleBodyWidth(spacing);
    int count = 0;
    for (int index = 0; index < candles.size(); index++) {
      if (candleDirection(candles, index) == direction) {
        count++;
      }
    }
    float[] wicks = new float[count * 4];
    float[] bodies = new float[count * 16];
    int wickOffset = 0;
    int bodyOffset = 0;
    for (int index = 0; index < candles.size(); index++) {
      if (candleDirection(candles, index) != direction) {
        continue;
      }
      PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
      float x =
          PriceChartBarGeometryV1.centerX(absoluteX, chartWidth, visibleCandles.size(), index);
      float highY = chartY(candle.high(), chartBottom, chartHeight, minimum, span);
      float lowY = chartY(candle.low(), chartBottom, chartHeight, minimum, span);
      wicks[wickOffset++] = x;
      wicks[wickOffset++] = lowY;
      wicks[wickOffset++] = x;
      wicks[wickOffset++] = highY;
      float openY = chartY(candle.open(), chartBottom, chartHeight, minimum, span);
      float closeY = chartY(candle.close(), chartBottom, chartHeight, minimum, span);
      float actualBottom = Math.min(openY, closeY);
      float actualHeight = Math.abs(openY - closeY);
      // 最小可见高度围绕真实开收中点扩展，不能只向上补足，否则下跌蜡烛会被画成上涨形状。
      float bodyHeight = Math.max(3f, actualHeight);
      float bodyBottom =
          actualHeight >= 3f
              ? actualBottom
              : Math.max(chartBottom, (openY + closeY) * 0.5f - bodyHeight * 0.5f);
      bodyBottom =
          Math.max(chartBottom, Math.min(chartBottom + chartHeight - bodyHeight, bodyBottom));
      float left = x - bodyWidth / 2f;
      float right = left + bodyWidth;
      bodies[bodyOffset++] = left;
      bodies[bodyOffset++] = bodyBottom;
      bodies[bodyOffset++] = right;
      bodies[bodyOffset++] = bodyBottom;
      bodies[bodyOffset++] = right;
      bodies[bodyOffset++] = bodyBottom + bodyHeight;
      bodies[bodyOffset++] = left;
      bodies[bodyOffset++] = bodyBottom + bodyHeight;
    }
    return new WorkstationCandleGeometryV1(wicks, bodies);
  }

  /** 把均线连续区间压成单份顶点与段长，缺失区间保持断线。 */
  static WorkstationMovingAverageGeometryV1 buildWorkstationMovingAverageGeometry(
      List<OptionalLong> average,
      int size,
      int rgb,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      long minimum,
      long span) {
    int presentCount = 0;
    int runCount = 0;
    boolean inRun = false;
    for (int index = 0; index < average.size(); index++) {
      if (average.get(index).isPresent()) {
        presentCount++;
        if (!inRun) {
          runCount++;
          inRun = true;
        }
      } else {
        inRun = false;
      }
    }
    float[] vertices = new float[presentCount * 2];
    int[] runLengths = new int[runCount];
    int vertexOffset = 0;
    int runIndex = -1;
    int runLength = 0;
    for (int index = 0; index < average.size(); index++) {
      if (!average.get(index).isPresent()) {
        if (runLength > 0) {
          runLengths[runIndex] = runLength;
          runLength = 0;
        }
        continue;
      }
      if (runLength == 0) {
        runIndex++;
      }
      float x = PriceChartBarGeometryV1.centerX(chartX, chartWidth, size, index);
      float normalized =
          span == 0L ? 0.5f : (average.get(index).getAsLong() - minimum) / (float) span;
      vertices[vertexOffset++] = x;
      vertices[vertexOffset++] = chartBottom + chartHeight * normalized;
      runLength++;
    }
    if (runLength > 0) {
      runLengths[runIndex] = runLength;
    }
    return new WorkstationMovingAverageGeometryV1(rgb, vertices, runLengths);
  }

  void drawTechnicalIndicator(
      PriceChartRenderSeriesV1 series,
      PriceChartIndicatorV1 indicator,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      int visibleStart,
      int visibleCount,
      float alphaMult) {
    if (indicator == PriceChartIndicatorV1.NONE || visibleCount <= 0) {
      return;
    }
    if (indicator == PriceChartIndicatorV1.MACD && series.macd() != null) {
      drawMacd(
          series.macd(),
          chartX,
          chartBottom,
          chartWidth,
          chartHeight,
          visibleStart,
          visibleCount,
          alphaMult);
    } else if (indicator == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
      drawKdj(
          series.kdj(),
          chartX,
          chartBottom,
          chartWidth,
          chartHeight,
          visibleStart,
          visibleCount,
          alphaMult);
    }
  }

  void drawMacd(
      PriceChartTechnicalIndicatorsV1.MacdSeries series,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      int visibleStart,
      int visibleCount,
      float alphaMult) {
    int end = Math.min(series.dif().size(), visibleStart + visibleCount);
    long maximum = 1L;
    for (int index = visibleStart; index < end; index++) {
      maximum = Math.max(maximum, Math.abs(series.dif().get(index).orElse(0L)));
      maximum = Math.max(maximum, Math.abs(series.dea().get(index).orElse(0L)));
      maximum = Math.max(maximum, Math.abs(series.histogram().get(index).orElse(0L)));
    }
    float zeroY = chartBottom + chartHeight * 0.5f;
    drawLine(chartX, zeroY, chartX + chartWidth, zeroY, WORKSTATION_GRID, alphaMult);
    float spacing = PriceChartBarGeometryV1.spacing(chartWidth, visibleCount);
    float barWidth = Math.max(1f, Math.min(6f, spacing * 0.55f));
    for (int offset = 0; offset < visibleCount; offset++) {
      int index = visibleStart + offset;
      if (index >= end || !series.histogram().get(index).isPresent()) {
        continue;
      }
      long value = series.histogram().get(index).getAsLong();
      float y = chartBottom + chartHeight * (0.5f - value / (2f * maximum));
      float x = PriceChartBarGeometryV1.centerX(chartX, chartWidth, visibleCount, offset);
      Color color = value >= 0L ? session().directionUp : session().directionDown;
      drawFilledRect(
          x - barWidth / 2f,
          Math.min(y, zeroY),
          barWidth,
          Math.max(1f, Math.abs(zeroY - y)),
          color,
          alphaMult * 0.72f);
    }
    drawOptionalSeries(
        series.dif(),
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        visibleStart,
        visibleCount,
        maximum,
        true,
        WORKSTATION_MA5,
        alphaMult);
    drawOptionalSeries(
        series.dea(),
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        visibleStart,
        visibleCount,
        maximum,
        true,
        WORKSTATION_MA10,
        alphaMult);
  }

  static void drawKdj(
      PriceChartTechnicalIndicatorsV1.KdjSeries series,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      int visibleStart,
      int visibleCount,
      float alphaMult) {
    for (int level = 0; level <= 2; level++) {
      float y = chartBottom + chartHeight * level / 2f;
      drawLine(chartX, y, chartX + chartWidth, y, WORKSTATION_GRID, alphaMult);
    }
    drawOptionalSeries(
        series.k(),
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        visibleStart,
        visibleCount,
        10_000L,
        false,
        WORKSTATION_MA5,
        alphaMult);
    drawOptionalSeries(
        series.d(),
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        visibleStart,
        visibleCount,
        10_000L,
        false,
        WORKSTATION_MA10,
        alphaMult);
    drawOptionalSeries(
        series.j(),
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        visibleStart,
        visibleCount,
        10_000L,
        false,
        WORKSTATION_MA20,
        alphaMult);
  }

  static void drawOptionalSeries(
      List<OptionalLong> values,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      int visibleStart,
      int visibleCount,
      long maximum,
      boolean signed,
      Color color,
      float alphaMult) {
    int end = Math.min(values.size(), visibleStart + visibleCount);
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    // 图表网格和普通参考线必须显式恢复一像素线宽，不能继承趋势线的 2px 状态。
    GL11.glLineWidth(runtimeLineWidth(1f));
    GL11.glColor4f(
        color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, alphaMult);
    GL11.glLineWidth(runtimeLineWidth(1.3f));
    boolean drawing = false;
    for (int index = visibleStart; index < end; index++) {
      if (!values.get(index).isPresent()) {
        if (drawing) {
          GL11.glEnd();
          drawing = false;
        }
        continue;
      }
      if (!drawing) {
        GL11.glBegin(GL11.GL_LINE_STRIP);
        drawing = true;
      }
      float normalized;
      if (signed) {
        normalized =
            0.5f
                + Math.max(-1f, Math.min(1f, values.get(index).getAsLong() / (float) maximum))
                    * 0.5f;
      } else {
        normalized = Math.max(0f, Math.min(1f, values.get(index).getAsLong() / (float) maximum));
      }
      GL11.glVertex2f(
          PriceChartBarGeometryV1.centerX(chartX, chartWidth, visibleCount, index - visibleStart),
          chartBottom + chartHeight * normalized);
    }
    if (drawing) {
      GL11.glEnd();
    }
    GL11.glPopAttrib();
  }

  void pollChartPointerInput() {
    if (!session().isCommodityWorkspaceActive()) {
      session().chartDragActive = false;
      session().chartCrosshairVisible = false;
      return;
    }
    if (!session().workstationChartVisible
        || (!session().displaySnapshot().isPresent() && !session().isCommodityWorkspaceActive())
        || session().workstationChartInstrumentId == null
        || lastChartDrawWidth <= 0f
        || lastChartDrawHeight <= 0f) {
      session().chartDragActive = false;
      session().clearChartHover();
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles = session().currentChartCandles();
    if (candles.isEmpty()) {
      session().chartDragActive = false;
      session().clearChartHover();
      return;
    }
    session().ensureChartViewport(session().workstationChartInstrumentId, candles.size());
    float mouseX = Mouse.getX();
    float mouseY = Mouse.getY();
    boolean hovered =
        mouseX >= lastChartDrawX
            && mouseX <= lastChartDrawX + lastChartDrawWidth
            && mouseY >= lastChartDrawBottom
            && mouseY <= lastChartDrawBottom + lastChartDrawHeight;
    session().chartCrosshairVisible = hovered;
    if (hovered) {
      session().chartCrosshairX =
          Math.max(lastChartDrawX, Math.min(lastChartDrawX + lastChartDrawWidth, mouseX));
      session().chartCrosshairY =
          Math.max(
              lastChartDrawBottom, Math.min(lastChartDrawBottom + lastChartDrawHeight, mouseY));
      updateChartHoverData(candles, session().chartCrosshairX, session().chartCrosshairY);
      refreshChartReadoutLabel();
    } else if (!session().chartDragActive) {
      session().chartHoveredCandleIndex = -1;
      refreshChartReadoutLabel();
    }
    boolean leftDown = Mouse.isButtonDown(0);
    if (hovered && leftDown && !session().chartDragActive) {
      session().chartDragActive = true;
      session().chartDragLastPointerX = mouseX;
    } else if (!leftDown) {
      if (session().chartDragActive) {
        session().chartDragActive = false;
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
      }
    }
    if (!session().chartDragActive) {
      return;
    }
    float deltaX = mouseX - session().chartDragLastPointerX;
    session().chartDragLastPointerX = mouseX;
    if (deltaX == 0) {
      return;
    }
    float pixelsPerPoint =
        lastChartDrawWidth / Math.max(1f, session().chartViewport.visiblePointCount() - 1f);
    int points = Math.max(1, Math.round(Math.abs(deltaX) / pixelsPerPoint));
    PriceChartViewportV1 next =
        deltaX > 0
            ? session().chartViewport.panOlder(points)
            : session().chartViewport.panNewer(points);
    if (!next.equals(session().chartViewport)) {
      session().chartViewport = next;
      if (hovered) {
        updateChartHoverData(candles, session().chartCrosshairX, session().chartCrosshairY);
      }
      refreshChartReadoutLabel();
      refreshChartAxisLabels();
      refreshChartPriceAxisLabels();
      refreshChartIndicatorLegendLabel();
    }
  }

  void updateChartHoverData(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, float mouseX, float mouseY) {
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session().visibleChartCandles(candles);
    float xRatio =
        Math.max(0f, Math.min(1f, (mouseX - lastChartDrawX) / Math.max(1f, lastChartDrawWidth)));
    if (session().chartMode == ChartMode.LINE) {
      int index =
          Math.min(
              visibleCandles.size() - 1,
              Math.round(xRatio * Math.max(0, visibleCandles.size() - 1)));
      session().chartHoveredCandleIndex = index;
      long value = visibleCandles.get(index).close();
      session().chartHoverOpenRaw = value;
      session().chartHoverHighRaw = value;
      session().chartHoverLowRaw = value;
      session().chartHoverCloseRaw = value;
      return;
    }
    float spacing = PriceChartBarGeometryV1.spacing(lastChartDrawWidth, visibleCandles.size());
    float plotStart = lastChartDrawX;
    if (mouseX < plotStart) {
      session().chartHoveredCandleIndex = -1;
      return;
    }
    int index =
        Math.min(
            visibleCandles.size() - 1,
            (int) Math.floor((mouseX - plotStart) / Math.max(1f, spacing)));
    PriceChartProjectedSeriesV1.CandleV1 candle = visibleCandles.get(Math.max(0, index));
    session().chartHoveredCandleIndex = index;
    session().chartHoverOpenRaw = candle.open();
    session().chartHoverHighRaw = candle.high();
    session().chartHoverLowRaw = candle.low();
    session().chartHoverCloseRaw = candle.close();
  }

  /** 在真实蜡烛桶上绘制公开事件三角；事件压力不参与价格或订单计算。 */
  void drawChartEventMarkers(
      CommittedSnapshotV1 snapshot,
      String instrumentId,
      int startIndex,
      int endExclusive,
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles,
      float chartX,
      float chartBottom,
      float chartTop,
      float chartWidth,
      long minimum,
      long span,
      float alphaMult) {
    if (visibleCandles.isEmpty()) {
      return;
    }
    if (session().chartEventSnapshot != snapshot
        || !Objects.equals(session().chartEventInstrumentId, instrumentId)
        || session().chartEventPeriod != session().chartPeriod
        || session().chartEventStartIndex != startIndex
        || session().chartEventEndExclusive != endExclusive) {
      session().chartEventSnapshot = snapshot;
      session().chartEventInstrumentId = instrumentId;
      session().chartEventPeriod = session().chartPeriod;
      session().chartEventStartIndex = startIndex;
      session().chartEventEndExclusive = endExclusive;
      session().chartEventMarkerCache =
          PriceChartEventMarkerProjectionV1.project(
              visibleCandles, session().chartEventInputs(snapshot, instrumentId));
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glBegin(GL11.GL_TRIANGLES);
    for (PriceChartEventMarkerProjectionV1.MarkerV1 marker : session().chartEventMarkerCache) {
      if (marker.candleIndex() < 0 || marker.candleIndex() >= visibleCandles.size()) {
        continue;
      }
      PriceChartProjectedSeriesV1.CandleV1 candle = visibleCandles.get(marker.candleIndex());
      float x =
          PriceChartBarGeometryV1.centerX(
              chartX, chartWidth, visibleCandles.size(), marker.candleIndex());
      float highY = chartY(candle.high(), chartBottom, chartTop - chartBottom, minimum, span);
      float centerY = Math.min(chartTop - 7f, highY + 8f);
      float halfWidth = marker.count() > 1 ? 4.5f : 3.5f;
      Color color =
          marker.netPressureBps() > 0L
              ? session().directionBuy
              : marker.netPressureBps() < 0L ? session().directionSell : WORKSTATION_ACCENT;
      GL11.glColor4f(
          color.getRed() / 255f,
          color.getGreen() / 255f,
          color.getBlue() / 255f,
          alphaMult * 0.92f);
      GL11.glVertex2f(x, centerY + 5f);
      GL11.glVertex2f(x - halfWidth, centerY - 3f);
      GL11.glVertex2f(x + halfWidth, centerY - 3f);
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  void drawChartOverlays(
      CommittedSnapshotV1 snapshot,
      String instrumentId,
      long currentTick,
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      long minimum,
      long span,
      float alphaMult) {
    if (session().chartOverlaySnapshot != snapshot
        || !Objects.equals(session().chartOverlayInstrumentId, instrumentId)
        || session().chartOverlayPointCount != visibleCandles.size()
        || session().chartOverlayTick != currentTick
        || session().chartOverlayPeriod != session().chartPeriod) {
      Optional<FillStagedCommitMarketStateV1> market =
          TradingTerminalSessionController.marketForInstrument(snapshot, instrumentId);
      long currentDayId = market.map(value -> value.snapshot().dayId()).orElse(-1L);
      session().chartOverlaySnapshot = snapshot;
      session().chartOverlayInstrumentId = instrumentId;
      session().chartOverlayPointCount = visibleCandles.size();
      session().chartOverlayTick = currentTick;
      session().chartOverlayPeriod = session().chartPeriod;
      session().chartOverlayCache =
          currentDayId < 0L
              ? Collections.<PriceChartOverlayProjectionV1.OverlayV1>emptyList()
              : PriceChartOverlayProjectionV1.project(
                  instrumentId,
                  currentDayId,
                  currentTick,
                  session().chartOverlayInputs(snapshot, instrumentId));
    }
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays = session().chartOverlayCache;
    for (PriceChartOverlayProjectionV1.OverlayV1 overlay : overlays) {
      long rawPrice = overlay.priceRaw();
      if (rawPrice < minimum || rawPrice > minimum + span) {
        continue;
      }
      float y = chartY(rawPrice, chartBottom, chartHeight, minimum, span);
      Color color = chartOverlayColor(overlay.kind());
      if (overlay.kind().marker()) {
        int candleIndex =
            TradingTerminalSessionController.markerCandleIndex(visibleCandles, overlay);
        if (candleIndex < 0) {
          continue;
        }
        float x =
            PriceChartBarGeometryV1.centerX(chartX, chartWidth, visibleCandles.size(), candleIndex);
        float markerCenterY =
            Math.max(chartBottom + 9f, Math.min(chartBottom + chartHeight - 9f, y));
        drawChartTradeMarker(
            overlay.kind() == PriceChartOverlayProjectionV1.Kind.RISK_FILL
                ? "T"
                : overlay.kind() == PriceChartOverlayProjectionV1.Kind.BUY_FILL ? "B" : "S",
            x,
            markerCenterY,
            color,
            alphaMult);
      } else if (overlay.kind() == PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE) {
        drawGradientDashedHorizontalLine(
            chartX, y, chartX + chartWidth, alphaMult, span <= Price.SCALE / 100L);
      } else {
        drawChartOverlayLine(overlay.kind(), chartX, y, chartWidth, color, alphaMult);
        drawChartOverlayCode(
            TradingTerminalSessionController.chartOverlayCode(overlay.kind()),
            chartX + chartWidth - 29f,
            Math.min(chartBottom + chartHeight - 7f, y + 2f),
            color,
            alphaMult);
      }
    }
  }

  Color chartOverlayColor(PriceChartOverlayProjectionV1.Kind kind) {
    switch (kind) {
      case CURRENT_PRICE:
        return WORKSTATION_ACCENT;
      case POSITION_COST:
        return WORKSTATION_INFO;
      case LIQUIDATION:
      case RISK_FILL:
        return session().directionSell;
      case STOP_TRIGGER:
        return WORKSTATION_WARM;
      case TAKE_PROFIT:
        return session().directionBuy;
      case LIMIT_BUY:
      case BUY_FILL:
        return session().directionBuy;
      case LIMIT_SELL:
      case SELL_FILL:
        return session().directionSell;
      default:
        throw new AssertionError("unreachable chart overlay kind");
    }
  }

  static void drawChartOverlayLine(
      PriceChartOverlayProjectionV1.Kind kind,
      float chartX,
      float y,
      float chartWidth,
      Color color,
      float alphaMult) {
    boolean dashed =
        kind == PriceChartOverlayProjectionV1.Kind.LIQUIDATION
            || kind == PriceChartOverlayProjectionV1.Kind.STOP_TRIGGER
            || kind == PriceChartOverlayProjectionV1.Kind.TAKE_PROFIT;
    if (!dashed) {
      drawLine(chartX, y, chartX + chartWidth, y, color, alphaMult * 0.82f);
      return;
    }
    float dash = 7f;
    float gap = 4f;
    for (float x = chartX; x < chartX + chartWidth; x += dash + gap) {
      drawLine(x, y, Math.min(chartX + chartWidth, x + dash), y, color, alphaMult * 0.92f);
    }
  }

  void drawChartOverlayCode(String code, float x, float y, Color color, float alphaMult) {
    if (code == null || code.isEmpty()) {
      return;
    }
    StarsectorBitmapFontV1 font = StarsectorBitmapFontV1.load("small_fonts8");
    if (font == null) {
      return;
    }
    StarsectorUiRenderContext renderContext = renderContext(alphaMult);
    font.drawLine(
        renderContext,
        code,
        UiRect.hostBounds(x, y, Math.max(1f, font.measureWidth(code)), 10f),
        color,
        clamp01(alphaMult) * 0.9f,
        UiTextAlignment.LEFT);
  }

  /** 成交标记使用独立的实心圆角底，不依赖字体图集是否成功加载。 */
  void drawChartTradeMarker(
      String code, float centerX, float centerY, Color color, float alphaMult) {
    float size = 16f;
    float left = centerX - size * 0.5f;
    float bottom = centerY - size * 0.5f;
    drawFilledRoundedRect(
        left - 1.5f, bottom - 2.5f, size + 3f, size + 3f, 5f, Color.BLACK, alphaMult * 0.52f);
    drawFilledRoundedRect(left, bottom, size, size, 4f, color, alphaMult * 0.96f);
    drawChartMarkerGlyph(code, left + 4f, bottom + 4f, alphaMult);
  }

  /** 以 1.6px 黑色线段绘制 B/S/T，避免小字体纹理缺失时标记再次不可见。 */
  static void drawChartMarkerGlyph(String code, float x, float y, float alphaMult) {
    if (code == null || code.isEmpty()) {
      return;
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glLineWidth(runtimeLineWidth(1.6f));
    setLineColor(Color.BLACK, alphaMult);
    GL11.glBegin(GL11.GL_LINES);
    char glyph = Character.toUpperCase(code.charAt(0));
    if (glyph == 'B') {
      GL11.glVertex2f(x, y);
      GL11.glVertex2f(x, y + 8f);
      GL11.glVertex2f(x, y + 8f);
      GL11.glVertex2f(x + 6f, y + 8f);
      GL11.glVertex2f(x + 6f, y + 8f);
      GL11.glVertex2f(x + 7f, y + 7f);
      GL11.glVertex2f(x + 7f, y + 7f);
      GL11.glVertex2f(x + 7f, y + 5f);
      GL11.glVertex2f(x + 7f, y + 5f);
      GL11.glVertex2f(x + 6f, y + 4f);
      GL11.glVertex2f(x + 6f, y + 4f);
      GL11.glVertex2f(x, y + 4f);
      GL11.glVertex2f(x, y + 4f);
      GL11.glVertex2f(x + 6f, y + 4f);
      GL11.glVertex2f(x + 6f, y + 4f);
      GL11.glVertex2f(x + 7f, y + 3f);
      GL11.glVertex2f(x + 7f, y + 3f);
      GL11.glVertex2f(x + 7f, y + 1f);
      GL11.glVertex2f(x + 7f, y + 1f);
      GL11.glVertex2f(x + 6f, y);
      GL11.glVertex2f(x + 6f, y);
      GL11.glVertex2f(x, y);
    } else if (glyph == 'S') {
      GL11.glVertex2f(x + 7f, y + 8f);
      GL11.glVertex2f(x, y + 8f);
      GL11.glVertex2f(x, y + 8f);
      GL11.glVertex2f(x, y + 4f);
      GL11.glVertex2f(x, y + 4f);
      GL11.glVertex2f(x + 7f, y + 4f);
      GL11.glVertex2f(x + 7f, y + 4f);
      GL11.glVertex2f(x + 7f, y);
      GL11.glVertex2f(x + 7f, y);
      GL11.glVertex2f(x, y);
    } else {
      GL11.glVertex2f(x, y + 8f);
      GL11.glVertex2f(x + 8f, y + 8f);
      GL11.glVertex2f(x + 4f, y + 8f);
      GL11.glVertex2f(x + 4f, y);
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  void refreshChartIndicatorLegendLabel() {
    if (chartIndicatorLegendLabel == null) {
      return;
    }
    String text = session().chartIndicatorLegendText();
    if (!text.equals(chartIndicatorLegendLabel.getText())) {
      chartIndicatorLegendLabel.setText(text);
    }
  }

  void refreshChartReadoutLabel() {
    if (chartReadoutLabel == null
        || (!session().displaySnapshot().isPresent() && !session().isCommodityWorkspaceActive())) {
      return;
    }
    String text = session().chartReadoutText();
    if (!text.equals(chartReadoutLabel.getText())) {
      chartReadoutLabel.setText(text);
    }
  }

  void refreshChartAxisLabels() {
    if (chartAxisLabels.isEmpty()
        || (!session().displaySnapshot().isPresent() && !session().isCommodityWorkspaceActive())
        || session().workstationChartInstrumentId == null) {
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = session().currentChartCandles();
    if (allCandles.isEmpty()) {
      return;
    }
    session().ensureChartViewport(session().workstationChartInstrumentId, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session().visibleChartCandles(allCandles);
    List<PriceChartAxisModelV1.AxisTickV1> ticks = session().visibleChartAxisTicks(visibleCandles);
    int count = Math.min(chartAxisLabels.size(), ticks.size());
    for (int index = 0; index < count; index++) {
      String text = TradingTerminalSessionController.chartAxisText(ticks.get(index));
      LabelAPI label = chartAxisLabels.get(index);
      if (!text.equals(label.getText())) {
        label.setText(text);
      }
    }
  }

  /** 可见窗口或缩放变化时同步右侧价格锚点，避免网格已经变化而文字仍停在旧范围。 */
  void refreshChartPriceAxisLabels() {
    if (chartPriceAxisLabels.size() != 3
        || (!session().displaySnapshot().isPresent() && !session().isCommodityWorkspaceActive())
        || session().workstationChartInstrumentId == null) {
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = session().currentChartCandles();
    if (allCandles.isEmpty()) {
      return;
    }
    session().ensureChartViewport(session().workstationChartInstrumentId, allCandles.size());
    PriceChartRenderSeriesV1 series = session().chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 range = session().chartPriceRange(series);
    long minimum = range.minimum();
    long maximum = range.maximum();
    String[] values = {
      TradingTerminalSessionController.priceText(Price.ofRaw(maximum)),
      TradingTerminalSessionController.priceText(Price.ofRaw(minimum + (maximum - minimum) / 2L)),
      TradingTerminalSessionController.priceText(Price.ofRaw(minimum))
    };
    for (int index = 0; index < values.length; index++) {
      LabelAPI label = chartPriceAxisLabels.get(index);
      if (!values[index].equals(label.getText())) {
        label.setText(values[index]);
      }
    }
  }

  static float chartY(long value, float chartBottom, float chartHeight, long minimum, long span) {
    float normalized = span == 0L ? 0.5f : (value - minimum) / (float) span;
    return chartBottom + chartHeight * normalized;
  }

  static void drawFilledRect(
      float x, float y, float width, float height, Color color, float alphaMult) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glColor4f(
        color.getRed() / 255f,
        color.getGreen() / 255f,
        color.getBlue() / 255f,
        (color.getAlpha() / 255f) * alphaMult);
    GL11.glRectf(x, y, x + width, y + height);
    GL11.glPopAttrib();
  }

  /** 用三角扇绘制凸圆角矩形，避免成交标记退化为难以辨认的单像素字形。 */
  static void drawFilledRoundedRect(
      float x, float y, float width, float height, float radius, Color color, float alphaMult) {
    float safeWidth = Math.max(1f, width);
    float safeHeight = Math.max(1f, height);
    float safeRadius = Math.max(0f, Math.min(radius, Math.min(safeWidth, safeHeight) * 0.5f));
    if (color == null) {
      return;
    }
    if (safeRadius <= 0f) {
      drawFilledRect(x, y, safeWidth, safeHeight, color, alphaMult);
      return;
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    setFillColor(color, alphaMult);
    GL11.glBegin(GL11.GL_TRIANGLE_FAN);
    GL11.glVertex2f(x + safeWidth * 0.5f, y + safeHeight * 0.5f);
    // 四段圆弧形成可辨认的圆角，同时保持顶点数量固定，不在绘制热路径分配数组。
    drawRoundedCornerVertices(x + safeWidth - safeRadius, y + safeRadius, safeRadius, -90f, 0f);
    drawRoundedCornerVertices(
        x + safeWidth - safeRadius, y + safeHeight - safeRadius, safeRadius, 0f, 90f);
    drawRoundedCornerVertices(x + safeRadius, y + safeHeight - safeRadius, safeRadius, 90f, 180f);
    drawRoundedCornerVertices(x + safeRadius, y + safeRadius, safeRadius, 180f, 270f);
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  static void drawRoundedCornerVertices(
      float centerX, float centerY, float radius, float startDegrees, float endDegrees) {
    final int segments = 4;
    for (int index = 0; index <= segments; index++) {
      double angle = Math.toRadians(startDegrees + (endDegrees - startDegrees) * index / segments);
      GL11.glVertex2f(
          centerX + (float) Math.cos(angle) * radius, centerY + (float) Math.sin(angle) * radius);
    }
  }

  static void drawLine(float x1, float y1, float x2, float y2, Color color, float alphaMult) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glColor4f(
        color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, alphaMult);
    GL11.glBegin(GL11.GL_LINES);
    GL11.glVertex2f(x1, y1);
    GL11.glVertex2f(x2, y2);
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  /** 最新价覆盖线使用 1px 黄红渐变虚线；横盘历史降低透明度，避免变成粗重遮挡。 */
  static void drawGradientDashedHorizontalLine(
      float x1, float y, float x2, float alphaMult, boolean flatSeries) {
    if (!Float.isFinite(x1)
        || !Float.isFinite(x2)
        || !Float.isFinite(y)
        || x2 <= x1
        || alphaMult <= 0f) {
      return;
    }
    float alpha = clamp01(alphaMult) * (flatSeries ? 0.42f : 0.78f);
    float width = x2 - x1;
    float dash = 7f;
    float gap = 4f;
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glLineWidth(runtimeLineWidth(1f));
    GL11.glBegin(GL11.GL_LINES);
    float cursor = x1;
    while (cursor < x2) {
      float end = Math.min(x2, cursor + dash);
      float ratio = clamp01((cursor - x1) / Math.max(1f, width));
      GL11.glColor4f(1f, 0.72f - 0.54f * ratio, 0.18f - 0.02f * ratio, alpha);
      GL11.glVertex2f(cursor, y);
      GL11.glVertex2f(end, y);
      cursor = end + gap;
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  abstract void processInputEvents(List<InputEventAPI> events);

  abstract void recoverFromUiFailure(String operation, Throwable failure);
}
