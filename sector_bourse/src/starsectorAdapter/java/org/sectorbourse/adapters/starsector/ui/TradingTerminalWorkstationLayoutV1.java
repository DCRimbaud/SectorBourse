/*
 * 职责：构建并局部刷新稳定 retained UiRoot、区域树、浮层和命中目标，维持唯一滚动与焦点 owner。
 * 边界：布局只消费 presenter Content 和 session 投影，不直接执行 OpenGL 或业务计算。
 * 线程/生命周期：只在战役主线程访问；retained 树与 GL 资源随当前对话框关闭释放。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.ButtonAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.CutStyle;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.ui.StarsectorMarketReturnPresentationProjectionV1.ViewV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.AssetFilter;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.MarketSort;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.TicketFinancing;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.TicketMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.TicketSide;
import org.sectorbourse.adapters.starsector.ui.framework.AccountCalendarInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountCalendarViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountDashboardViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.AccountInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.GlyphButton;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRankingOverlayPanelV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.NumericInputModalV1;
import org.sectorbourse.adapters.starsector.ui.framework.OrdersDashboardContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.OrdersDashboardViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.OrdersInspectorViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.PortholeDeckViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.RetainedPageViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingModalScrimV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingOverlayPanelV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingPanelViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingSliderV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTextFieldV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTicketViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationProductionSceneV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.adapters.starsector.ui.framework.WatchlistToggleViewV1;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorBitmapFontV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.PositionAggregateV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionPresenterProjectionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionWorkstationContextV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.runtime.AccountDailyHistoryEntryV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyLifecycleTerminalStatusReadViewV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.diagnostics.RuntimeUiStageV1;
import org.sectorbourse.ui.AccountCalendarMetricV1;
import org.sectorbourse.ui.AccountCalendarScopeV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.MarketWatchColumnLayoutV1;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartVerticalBudgetV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingListWindowV1;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;
import org.sectorbourse.ui.TradingWorkstationSurfaceV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.ui.WorkstationButtonRowLayoutV1;
import org.sectorbourse.ui.WorkstationTextBudgetV1;

abstract class TradingTerminalWorkstationLayoutV1 extends TradingTerminalWorkstationPresenterV1 {
  /** 单帧可传出的主内容舷窗上限；订单页当前最多两个，其余页面保留扩展余量。 */
  private static final int MAX_MAIN_PORTHOLES = 4;

  /** 每帧复用的主内容开口数组，避免渲染热路径创建 List 或装箱对象。 */
  private final UiRect[] mainPortholes = new UiRect[MAX_MAIN_PORTHOLES];

  @Override
  public void renderBelow(float alphaMult) {
    if (!session().nativeWorkstation
        || workstationClosing
        || workstationPosition == null
        || workstationLayout == null) {
      return;
    }
    try {
      renderBelowFrame(alphaMult);
    } catch (RuntimeException | LinkageError failure) {
      handleUiRenderFailure("renderBelow", failure);
    }
  }

  void renderBelowFrame(float alphaMult) {
    float alpha = TradingTerminalWorkstationPaintV1.clamp01(alphaMult);
    int chartPortholeCount =
        Math.max(0, Math.min(MAX_MAIN_PORTHOLES, activeWorkstationPortholeCount()));
    for (int index = 0; index < chartPortholeCount; index++) {
      mainPortholes[index] = activeWorkstationPorthole(index);
    }
    UiRect inspectorPorthole = activeWorkstationInspectorPorthole();
    UiRect railPorthole = activeWorkstationRailPorthole();
    long animationTimeNanos = System.nanoTime();
    // 视觉上层是实心深石墨壳体；舷窗区域通过裁剪挖空，继续透出底层 Campaign 星图。
    drawWorkstationChassis(
        alpha, mainPortholes, chartPortholeCount, inspectorPorthole, railPorthole);
    drawHeaderSegments(alpha);
    if (workstationLayout.marketWatch().width() > 0f) {
      TradingWorkstationLayoutV1.Bounds marketWatch = workstationLayout.marketWatch();
      if (railPorthole.isPositive()) {
        drawRoundedLocalWithHole(
            WORKSTATION_PANEL,
            marketWatch.x(),
            marketWatch.y(),
            marketWatch.width(),
            marketWatch.height(),
            TradingWorkstationChromeV1.PANEL_RADIUS,
            TradingTerminalWorkstationPaintV1.clamp01(TradingWorkstationSurfaceV1.MARKET * alpha),
            railPorthole);
        drawWorkstationPortholeFrame(railPorthole, alpha, animationTimeNanos);
      } else {
        drawRoundedBounds(
            WORKSTATION_PANEL,
            marketWatch,
            TradingWorkstationSurfaceV1.MARKET * alpha,
            TradingWorkstationChromeV1.PANEL_RADIUS,
            animationTimeNanos);
      }
      drawWorkstationPanelOutline(marketWatch, alpha);
    }
    TradingWorkstationLayoutV1.Bounds quote = workstationLayout.quote();
    if (quote.width() > 0f && quote.height() > 0f) {
      // 行情页删除顶部概览条后 quote 是零高矩形；其他工作区仍沿用原信息条背板。
      drawRoundedBounds(
          WORKSTATION_PANEL_ALT,
          quote,
          TradingWorkstationSurfaceV1.INFO_STRIP * alpha,
          TradingWorkstationChromeV1.PANEL_RADIUS,
          animationTimeNanos);
      drawWorkstationPanelOutline(quote, alpha);
    }
    TradingWorkstationLayoutV1.Bounds chart = workstationLayout.chart();
    if (chartPortholeCount == 1 && mainPortholes[0].isPositive()) {
      UiRect chartPorthole = mainPortholes[0];
      drawRoundedLocalWithHole(
          WORKSTATION_CHART,
          chart.x(),
          chart.y(),
          chart.width(),
          chart.height(),
          TradingWorkstationChromeV1.PANEL_RADIUS,
          TradingTerminalWorkstationPaintV1.clamp01(TradingWorkstationSurfaceV1.CHART * alpha),
          chartPorthole);
      drawWorkstationPortholeFrame(chartPorthole, alpha, animationTimeNanos);
      drawWorkstationPanelOutline(chart, alpha);
    } else if (chartPortholeCount == 0) {
      drawRoundedBounds(
          WORKSTATION_CHART,
          chart,
          TradingWorkstationSurfaceV1.CHART * alpha,
          TradingWorkstationChromeV1.PANEL_RADIUS,
          animationTimeNanos);
      drawWorkstationPanelOutline(chart, alpha);
    } else {
      // 多舷窗页面由 retained 主视图自己按所有开口裁出背板并保留边框安全带；
      // 壳层只负责挖空底盘与逐框绘制，禁止再画一块会覆盖开口的单孔面板。
      for (int index = 0; index < chartPortholeCount; index++) {
        if (mainPortholes[index].isPositive()) {
          drawWorkstationPortholeFrame(mainPortholes[index], alpha, animationTimeNanos);
        }
      }
    }
    if (workstationInspectorBounds != null) {
      TradingWorkstationLayoutV1.Bounds inspector = workstationInspectorBounds;
      if (inspectorPorthole.isPositive()) {
        drawRoundedLocalWithHole(
            WORKSTATION_PANEL_ALT,
            inspector.x(),
            inspector.y(),
            inspector.width(),
            inspector.height(),
            TradingWorkstationChromeV1.PANEL_RADIUS,
            TradingTerminalWorkstationPaintV1.clamp01(TradingWorkstationSurfaceV1.TICKET * alpha),
            inspectorPorthole);
        drawWorkstationPortholeFrame(inspectorPorthole, alpha, animationTimeNanos);
      } else {
        drawRoundedSolidBounds(
            WORKSTATION_PANEL_ALT,
            inspector,
            TradingWorkstationSurfaceV1.TICKET * alpha,
            TradingWorkstationChromeV1.PANEL_RADIUS,
            animationTimeNanos);
      }
      drawWorkstationPanelOutline(inspector, alpha);
    }
  }

  @Override
  public void render(float alphaMult) {
    if (!session().nativeWorkstation
        || workstationClosing
        || workstationPosition == null
        || workstationLayout == null) {
      return;
    }
    long renderStartNanos = System.nanoTime();
    RuntimePerformanceTelemetryV1.recordFrame(session().campaignDiagnostics, renderStartNanos);
    try {
      try {
        renderFrame(alphaMult);
      } catch (RuntimeException | LinkageError failure) {
        handleUiRenderFailure("render", failure);
      }
    } finally {
      RuntimePerformanceTelemetryV1.recordRenderDuration(
          session().campaignDiagnostics, System.nanoTime() - renderStartNanos);
    }
  }

  void renderFrame(float alphaMult) {
    float x = workstationPosition.getX();
    float y = workstationPosition.getY();
    float height = workstationPosition.getHeight();
    float frameAlpha = TradingTerminalWorkstationPaintV1.clamp01(alphaMult);
    drawWorkstationHoverAccents(frameAlpha);
    TradingTerminalWorkstationPaintV1.drawLine(
        x + scaled(navigationMarkerX),
        y + height - scaled(workstationLayout.navigation().bottom()) + scaled(1f),
        x + scaled(navigationMarkerX + navigationMarkerWidth),
        y + height - scaled(workstationLayout.navigation().bottom()) + scaled(1f),
        WORKSTATION_ACCENT,
        frameAlpha);
    if (session().numericInputTarget == null) {
      drawWorkstationChart(frameAlpha);
    }
  }

  /**
   * 行情详情是高频更新区，已经建立的标签树不能在每个 tick 重新挂载。
   *
   * <p>首次进入交易页仍由完整布局创建标签；后续只更新稳定的单行文本。切换工作区或布局失效时 才走区域重建，避免宿主保留旧 Tooltip 后形成肉眼可见的双层文字。
   */
  void refreshWorkstationQuoteRegion() {
    if (workstationLayout == null
        || workstationLayout.quote().width() <= 0f
        || workstationLayout.quote().height() <= 0f) {
      // 行情页没有顶部上下文条；清掉上一工作区可能残留的 retained 头视图，
      // 后续固定刷新调用也不能把文字重新挂到不存在的区域上。
      clearContextHeaderView();
      quotePanelState = null;
      return;
    }
    TradingWorkstationLayoutV1.Bounds quote = workstationLayout.quote();
    if (usesRetainedStockContextHeader()) {
      if (contextHeaderView != null
          && contextHeaderView.updateContent(stockContextHeaderContent())) {
        contextHeaderLayoutDirty = true;
        return;
      }
      rebuildWorkstationRegion(WorkstationRegionId.QUOTE);
      return;
    }
    if (session().navigation.current() == WorkspaceId.INSTRUMENT
        && quotePanelState != null
        && session().displaySnapshot().isPresent()) {
      updateStableQuotePanel(
          quotePanelState.tooltip, session().displaySnapshot().get(), quote.width());
      return;
    }
    rebuildWorkstationRegion(WorkstationRegionId.QUOTE);
  }

  boolean updateWorkstationMarketRows() {
    if (companyRailUiRoot != null && companyRailView != null) {
      return updateWorkstationCompanyRows();
    }
    if (marketRailUiRoot != null && marketRailView != null) {
      boolean updated = marketRailView.updateContent(buildMarketRailContent());
      if (updated) {
        marketRailLayoutDirty = true;
      }
      return updated;
    }
    if (workstationMarketContent == null || workstationMarketButtons.isEmpty()) {
      return false;
    }
    if (session().navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
      return updateWorkstationCompanyRows();
    }
    Optional<CommittedSnapshotV1> displayed = session().displaySnapshot();
    if (!displayed.isPresent()) {
      return false;
    }
    CommittedSnapshotV1 current = displayed.get();
    if (!workstationMarketUniverse.equals(current.markets().keySet())) {
      return false;
    }
    if (session().assetFilter == AssetFilter.POSITIONS
        && !workstationPositionUniverse.equals(session().heldInstrumentIds(current))) {
      return false;
    }
    // tick 变化只更新既有行的数据；显式排序请求通过 marketRegionRebuildRequested 重建顺序。
    List<String> visibleIds = new ArrayList<String>(workstationMarketButtons.keySet());
    int changedRows = 0;
    for (String instrumentId : visibleIds) {
      ButtonAPI button = workstationMarketButtons.get(instrumentId);
      LabelAPI nameLabel = workstationMarketNameLabels.get(instrumentId);
      LabelAPI changeLabel = workstationMarketChangeLabels.get(instrumentId);
      if (button == null || nameLabel == null || changeLabel == null) {
        return false;
      }
      FillStagedCommitMarketStateV1 market = current.markets().get(instrumentId);
      float rowWidth =
          button.getPosition() == null
              ? marketButtonWidth()
              : Math.max(1f, button.getPosition().getWidth());
      MarketWatchColumnLayoutV1.Layout columns = marketWatchColumnLayout(rowWidth);
      String name =
          workstationMarketContent.shortenString(
              session().marketWatchNameText(instrumentId), Math.max(1f, columns.nameWidth() - 2f));
      String change =
          workstationMarketContent.shortenString(
              session().marketWatchChangeText(current, instrumentId, market),
              Math.max(1f, columns.changeWidth() - 2f));
      if (name == null || name.isEmpty()) {
        name = session().marketWatchNameText(instrumentId);
      }
      if (change == null || change.isEmpty()) {
        change = "-";
      }
      String nextText = name + "\u0000" + change;
      String previousText = workstationMarketButtonTexts.get(instrumentId);
      if (!nextText.equals(previousText)) {
        changedRows++;
        nameLabel.setText(name);
        changeLabel.setText(change);
        workstationMarketButtonTexts.put(instrumentId, nextText);
        session()
            .logUiDetailed(
                "marketRow instrument="
                    + session().instrumentSectorCode(instrumentId)
                    + " old=\""
                    + previousText
                    + "\" new=\""
                    + nextText
                    + "\"");
      }
      boolean selected = instrumentId.equals(session().selectedInstrumentId);
      Color rowColor =
          selected ? WORKSTATION_ACCENT : marketChangeColor(current, instrumentId, market);
      nameLabel.setColor(rowColor);
      applyMarketWatchNameHighlight(nameLabel, name, instrumentId);
      changeLabel.setColor(rowColor);
      if (button.isChecked() != selected) {
        button.setChecked(selected);
      }
    }
    if (changedRows > 0) {
      session().logUiSummary("marketRowsChanged=" + changedRows);
    }
    return true;
  }

  static boolean sameStringKeys(List<String> expected, Map<String, ButtonAPI> actual) {
    if (expected.size() != actual.size()) {
      return false;
    }
    int index = 0;
    for (String key : actual.keySet()) {
      if (!expected.get(index++).equals(key)) {
        return false;
      }
    }
    return true;
  }

  float marketButtonWidth() {
    WorkstationRegion region = workstationRegions.get(WorkstationRegionId.MARKET);
    return region == null ? 240f : WorkstationTextBudgetV1.availableWidth(region.width, 24f);
  }

  /** 无滚动列表只挂载当前高度实际能看到的行，避免被裁剪内容继续吞掉输入和排版时间。 */
  static int marketRowCapacity(float height) {
    return Math.max(
        6,
        TradingListWindowV1.rowCapacity(
            height, 92f, 22f, TradingTerminalSessionController.MAX_RENDERED_WATCHLIST_ROWS));
  }

  void rebuildWorkstationRegion(WorkstationRegionId id) {
    session().logUiDetailed("regionRebuild=" + id);
    switch (id) {
      case MARKET:
        if (!workstationShowMarketWatch) {
          workstationMarketContent = null;
          workstationMarketButtons.clear();
          clearMarketWatchToggleView();
          workstationMarketButtonTexts.clear();
          workstationMarketNameLabels.clear();
          workstationMarketChangeLabels.clear();
          break;
        }
        TradingWorkstationLayoutV1.Bounds market = workstationLayout.marketWatch();
        beginWorkstationRegion(WorkstationRegionId.MARKET);
        if (session().navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
          buildWorkstationCompanyList(
              market.x() + 6f, market.y() + 6f, market.width() - 12f, market.height() - 12f);
        } else {
          buildWorkstationMarketList(
              market.x() + 6f, market.y() + 6f, market.width() - 12f, market.height() - 12f);
        }
        break;
      case QUOTE:
        TradingWorkstationLayoutV1.Bounds quote = workstationLayout.quote();
        if (quote.width() <= 0f || quote.height() <= 0f) {
          clearContextHeaderView();
          quotePanelState = null;
          break;
        }
        if (!usesRetainedStockContextHeader()
            && session().navigation.current() == WorkspaceId.INSTRUMENT
            && quotePanelState != null
            && session().displaySnapshot().isPresent()) {
          updateStableQuotePanel(
              quotePanelState.tooltip, session().displaySnapshot().get(), quote.width());
          break;
        }
        beginWorkstationRegion(WorkstationRegionId.QUOTE);
        buildWorkstationQuoteRegion(quote.x(), quote.y(), quote.width(), quote.height());
        break;
      case CHART:
        TradingWorkstationLayoutV1.Bounds chartBounds = workstationLayout.chart();
        beginWorkstationRegion(WorkstationRegionId.CHART);
        if (isSecondaryWorkspace(session().navigation.current())) {
          buildSecondaryWorkspaceContent(
              session().navigation.current(),
              chartBounds.x(),
              chartBounds.width(),
              chartBounds.height());
        } else if (session().navigation.current() == WorkspaceId.MARKETS) {
          buildMarketScreenerView(chartBounds.width(), chartBounds.height());
        } else {
          buildWorkstationPriceChart(
              chartBounds.x(), chartBounds.y(), chartBounds.width(), chartBounds.height());
        }
        break;
      case TICKET:
        if (!workstationShowInspector || workstationInspectorBounds == null) {
          break;
        }
        beginWorkstationRegion(WorkstationRegionId.TICKET);
        buildWorkstationTicket(
            workstationInspectorBounds.x(),
            workstationInspectorBounds.y(),
            workstationInspectorBounds.width(),
            workstationInspectorBounds.height());
        break;
      default:
        break;
    }
    activeWorkstationRegion = null;
  }

  void render() {
    if (dialog == null) {
      return;
    }
    session().refreshEconomySnapshot(false);
    TextPanelAPI text = session().nativeWorkstation ? null : dialog.getTextPanel();
    if (text != null) {
      text.clear();
      text.addPara(session().localization.text(TerminalLocalization.KEY_TITLE, "Sector Bourse"));
      text.addPara(
          session().localization.text(TerminalLocalization.KEY_BANNER, "Live trading terminal."),
          legacyMutedTextColor());
      text.addPara(
          session().label("sxb.ui.workspace.current", "Workspace")
              + ": "
              + session().workspaceLabel(session().navigation.current()),
          legacyInfoTextColor());
      renderPersistenceStatus(text);
    }
    CommittedSnapshotV1 previousRuntime = session().runtimeSnapshot.orElse(null);
    // 先刷新已提交运行时事实，再重建选项，确保展示的代际、订单版本和市场 tick 与玩家可选择的命令一致。
    session().runtimeSnapshot = renderRuntimeSession(text);
    session().logRuntimeDataChange(previousRuntime, session().runtimeSnapshot.orElse(null));
    if (text != null) {
      renderFeedback(text);
    }
    if (text != null && session().navigation.current() == WorkspaceId.DIAGNOSTICS) {
      if (!session().snapshot.isPresent()) {
        text.addPara(
            session()
                .localization
                .text(
                    TerminalLocalization.KEY_UNAVAILABLE,
                    "The game economy could not be read. No data was changed."),
            legacyWarningTextColor());
      } else {
        renderSnapshot(text, session().snapshot.get());
      }
    }
    if (session().nativeWorkstation) {
      configureWorkstationEscapeOption();
      if (!session().workstationRebuildPending) {
        rebuildWorkstation();
      }
    } else {
      configureOptions(session().runtimeSnapshot);
    }
  }

  /** 仅本地 UI 状态变化时重排原生区域，不重复读取运行时和游戏经济快照。 */
  void renderLocal() {
    if (dialog == null || workstationClosing) {
      return;
    }
    // 本地点击可能发生在游戏时钟/市场推进之后；重建投影前先拉齐 committed observation，
    // 否则旧 sequence 会让 ABI148/150 投影整体失败并清空当前页面。
    refreshWorkstationRuntimeSnapshotForInteraction();
    if (session().nativeWorkstation) {
      configureWorkstationEscapeOption();
      if (!session().workstationRebuildPending) {
        rebuildWorkstation();
      }
    } else {
      configureOptions(session().runtimeSnapshot);
    }
  }

  /** 在离散交互前同步一次 committed observation，避免陈旧 sequence 使动作/预览使用旧快照。 */
  void refreshWorkstationRuntimeSnapshotForInteraction() {
    CommittedSnapshotV1 previousRuntime = session().runtimeSnapshot.orElse(null);
    session().runtimeSnapshot = renderRuntimeSession(null);
    session().logRuntimeDataChange(previousRuntime, session().runtimeSnapshot.orElse(null));
  }

  void renderChartRegionFailure(TradingWorkstationLayoutV1.Bounds chart) {
    WorkstationRegion region = workstationRegions.get(WorkstationRegionId.CHART);
    if (region == null) {
      return;
    }
    region.clear();
    buildPriceChartMessage(
        chart.x(),
        chart.y(),
        chart.width(),
        chart.height(),
        session().label("sxb.ui.chart.unavailable", "Chart data is unavailable."));
  }

  /** 在当前工作台内绘制独立的止盈/止损计划弹窗。 */
  void rebuildExitPlanOverlay(float rootWidth, float rootHeight) {
    exitPlanUiRoot = null;
    exitPlanPanelView = null;
    if (exitPlanModalHost != null) {
      workstationRoot.removeComponent(exitPlanModalHost);
      exitPlanModalHost = null;
    }
    if (!session().exitPlanModalOpen || workstationRoot == null) {
      return;
    }
    int panelWidth = TradingOverlayPanelV1.exitPlanWidthFor(rootWidth);
    int panelHeight = TradingOverlayPanelV1.exitPlanHeightFor(rootHeight);
    float panelX = (rootWidth - panelWidth) * 0.5f;
    float panelY = (rootHeight - panelHeight) * 0.5f;
    TradingOverlayPanelV1 overlay =
        new TradingOverlayPanelV1(panelWidth, panelHeight, exitPlanFormContent(), 10, 6);
    exitPlanPanelView = overlay;
    UiRoot root = attachDataChainHealth(new UiRoot(new TradingModalScrimV1()));
    UiRect viewport = UiRect.viewport(rootWidth, rootHeight);
    root.layout(viewport);
    root.openLayer(
        UiLayerKindV1.MODAL,
        overlay,
        UiRect.hostBounds(panelX, panelY, panelWidth, panelHeight),
        null);
    for (UiNode target : overlay.focusTargets()) {
      root.registerFocusTarget(target);
    }
    if (!overlay.focusTargets().isEmpty()) {
      root.requestFocus(overlay.focusTargets().get(0));
    }
    exitPlanUiRoot = root;
    CustomPanelAPI modalHost =
        workstationRoot.createCustomPanel(
            scaled(rootWidth),
            scaled(rootHeight),
            new RetainedOverlayHostPlugin(root, workstationScale));
    workstationRoot.addComponent(modalHost).inTL(0f, 0f);
    workstationRoot.bringComponentToTop(modalHost);
    exitPlanModalHost = modalHost;
  }

  /** 在当前工作台内绘制独立公司目录迁移 Modal；与退出计划共用 retained 覆层。 */
  void rebuildCompanyCatalogMigrationOverlay(float rootWidth, float rootHeight) {
    companyCatalogMigrationUiRoot = null;
    if (companyCatalogMigrationModalHost != null) {
      if (workstationRoot != null) {
        workstationRoot.removeComponent(companyCatalogMigrationModalHost);
      }
      companyCatalogMigrationModalHost = null;
    }
    if (!session().companyCatalogMigrationModalOpen || workstationRoot == null) {
      return;
    }
    int panelWidth = TradingOverlayPanelV1.modalWidthFor(rootWidth);
    int panelHeight = TradingOverlayPanelV1.compactModalHeightFor(rootHeight);
    float panelX = (rootWidth - panelWidth) * 0.5f;
    float panelY = (rootHeight - panelHeight) * 0.5f;
    TradingOverlayPanelV1 overlay =
        new TradingOverlayPanelV1(
            panelWidth, panelHeight, companyCatalogMigrationFormContent(), 10, 6);
    UiRoot root = attachDataChainHealth(new UiRoot(new TradingModalScrimV1()));
    UiRect viewport = UiRect.viewport(rootWidth, rootHeight);
    root.layout(viewport);
    root.openLayer(
        UiLayerKindV1.MODAL,
        overlay,
        UiRect.hostBounds(panelX, panelY, panelWidth, panelHeight),
        null);
    for (UiNode target : overlay.focusTargets()) {
      root.registerFocusTarget(target);
    }
    if (!overlay.focusTargets().isEmpty()) {
      root.requestFocus(overlay.focusTargets().get(0));
    }
    companyCatalogMigrationUiRoot = root;
    CustomPanelAPI modalHost =
        workstationRoot.createCustomPanel(
            scaled(rootWidth),
            scaled(rootHeight),
            new RetainedOverlayHostPlugin(root, workstationScale));
    workstationRoot.addComponent(modalHost).inTL(0f, 0f);
    workstationRoot.bringComponentToTop(modalHost);
    companyCatalogMigrationModalHost = modalHost;
  }

  /** 在当前工作台内重建共享 retained 数值输入 Modal，旧原生输入和按钮路径不再参与。 */
  void rebuildNumericInputOverlay(float rootWidth, float rootHeight) {
    numericInputUiRoot = null;
    numericInputView = null;
    if (numericInputModalHost != null) {
      workstationRoot.removeComponent(numericInputModalHost);
      numericInputModalHost = null;
    }
    if (session().numericInputTarget == null || workstationRoot == null) {
      return;
    }
    int panelWidth = NumericInputModalV1.panelWidthFor(rootWidth);
    int panelHeight = NumericInputModalV1.panelHeightFor(rootHeight);
    NumericInputModalV1.Content content =
        new NumericInputModalV1.Content(
            session().numericInputTitle(),
            session().numericInputDraft,
            session().numericInputMode(),
            session().numericInputError == null
                ? session().numericInputPrompt()
                : session().numericInputError,
            session()
                .label(
                    "sxb.ui.input.keyboard_hint", "Type to replace · Enter confirm · Esc cancel"),
            session().label("sxb.ui.command.clear", "CLEAR"),
            session().label("sxb.ui.command.cancel", "CANCEL"),
            session().label("sxb.ui.command.submit", "CONFIRM"),
            session()::numericInputTextChanged,
            ignored -> session().confirmNumericInput(),
            session()::cancelNumericInput);
    numericInputView =
        new NumericInputModalV1(panelWidth, panelHeight, content, StarsectorUiClipboardV1.INSTANCE);
    UiRoot root = attachDataChainHealth(new UiRoot(new TradingModalScrimV1()));
    UiRect viewport = UiRect.viewport(rootWidth, rootHeight);
    root.layout(viewport);
    float panelX = (rootWidth - panelWidth) * 0.5f;
    float panelY = (rootHeight - panelHeight) * 0.5f;
    root.openLayer(
        UiLayerKindV1.MODAL,
        numericInputView,
        UiRect.hostBounds(panelX, panelY, panelWidth, panelHeight),
        null);
    for (UiNode target : numericInputView.focusTargets()) {
      root.registerFocusTarget(target);
    }
    root.requestFocus(numericInputView.input());
    numericInputUiRoot = root;
    CustomPanelAPI modalHost =
        workstationRoot.createCustomPanel(
            scaled(rootWidth),
            scaled(rootHeight),
            new RetainedOverlayHostPlugin(root, workstationScale));
    workstationRoot.addComponent(modalHost).inTL(0f, 0f);
    workstationRoot.bringComponentToTop(modalHost);
    numericInputModalHost = modalHost;
  }

  /**
   * 按当前热力图权重重建板块/公司排行 Modal。
   *
   * <p>浮层只在行情工作区、热力图模式和 {@code marketRankingOpen} 同时成立时存在。 它直接消费 {@link
   * MarketScreenerViewV1#content()}，确保按钮、色块和排行使用同一份筛选结果； 内容建筑、窗口缩放和工作区切换都走这里，避免留下仍能截获输入的旧宿主组件。
   */
  void rebuildMarketRankingOverlay(float rootWidth, float rootHeight) {
    clearMarketRankingOverlayHost();
    if (!session().marketRankingOpen
        || workstationRoot == null
        || session().navigation.current() != WorkspaceId.MARKETS
        || marketScreenerView == null
        || marketScreenerView.content().selectedView() != MarketScreenerContentV1.ViewV1.HEATMAP) {
      return;
    }
    MarketScreenerContentV1 rankingContent = marketScreenerView.content();
    int panelWidth = MarketRankingOverlayPanelV1.widthFor(rootWidth);
    int panelHeight =
        MarketRankingOverlayPanelV1.heightFor(rootHeight, rankingContent.rows().size());
    float panelX = (rootWidth - panelWidth) * 0.5f;
    float panelY = (rootHeight - panelHeight) * 0.5f;
    MarketRankingOverlayPanelV1 overlay =
        new MarketRankingOverlayPanelV1(
            panelWidth,
            panelHeight,
            rankingContent,
            session().label("sxb.ui.readonly.close", "Close"),
            () -> {
              // 关闭按钮没有后续业务动作，因此清掉浮层状态后主动刷新基础页。
              closeMarketRankingOverlay();
              renderLocal();
            },
            this::closeMarketRankingOverlay);
    marketRankingView = overlay;
    UiRoot root = attachDataChainHealth(new UiRoot(new TradingModalScrimV1()));
    UiRect viewport = UiRect.viewport(rootWidth, rootHeight);
    root.layout(viewport);
    root.openLayer(
        UiLayerKindV1.MODAL,
        overlay,
        UiRect.hostBounds(panelX, panelY, panelWidth, panelHeight),
        null);
    for (UiNode target : overlay.focusTargets()) {
      root.registerFocusTarget(target);
    }
    root.requestFocus(overlay.closeButton());
    marketRankingUiRoot = root;
    CustomPanelAPI modalHost =
        workstationRoot.createCustomPanel(
            scaled(rootWidth),
            scaled(rootHeight),
            new RetainedOverlayHostPlugin(root, workstationScale));
    workstationRoot.addComponent(modalHost).inTL(0f, 0f);
    workstationRoot.bringComponentToTop(modalHost);
    marketRankingModalHost = modalHost;
  }

  /** 关闭并释放排行 Modal 的真实宿主、焦点根和面板引用；不负责基础页重绘。 */
  void closeMarketRankingOverlay() {
    session().marketRankingOpen = false;
    clearMarketRankingOverlayHost();
  }

  /** 仅移除已挂接的排行 Modal 组件与引用；调用方负责决定是否清除会话打开标志。 */
  private void clearMarketRankingOverlayHost() {
    if (marketRankingModalHost != null && workstationRoot != null) {
      workstationRoot.removeComponent(marketRankingModalHost);
    }
    marketRankingModalHost = null;
    marketRankingUiRoot = null;
    marketRankingView = null;
  }

  /** 数字草稿变化只更新文本，不重建模态层、按钮树或宿主面板。 */
  void refreshNumericInputOverlay() {
    if (numericInputView == null) {
      return;
    }
    if (!Objects.equals(session().numericInputDraft, numericInputView.text())) {
      numericInputView.setText(session().numericInputDraft);
    }
    numericInputView.setError(session().numericInputError);
  }

  boolean canReuseWorkstationShell(float width, float height) {
    if (workstationContent == null
        || workstationRegions.isEmpty()
        || workstationWorkspace != session().navigation.current()
        || workstationShowMarketWatch != shouldShowMarketWatch(session().navigation.current())
        || workstationShowInspector != shouldShowInspector()
        || Math.abs(workstationBuiltScale - workstationScale) > 0.0001f
        || workstationLayout == null) {
      return false;
    }
    return Math.abs(scaled(workstationLayout.header().width()) - width) < 1f
        && Math.abs(scaled(workstationLayout.header().height()) - height) < 1f;
  }

  boolean shouldShowInspector() {
    // 观景台需要尽可能大的连续透明开口；行情页整体删除右侧市场信息栏。
    // 两者都不保留右侧检查器占位，其余交易/订单/账户/公司页维持原规则。
    return session().workstationInspectorOpen
        && session().navigation.current() != WorkspaceId.PORTHOLE
        && session().navigation.current() != WorkspaceId.MARKETS;
  }

  /** 行情页不显示顶部概览条；其他工作区继续保留同一布局契约下的上下文信息条。 */
  boolean shouldShowQuoteStrip() {
    return session().navigation.current() != WorkspaceId.MARKETS;
  }

  /** 左栏在市场、交易和公司研究页承载当前工作区需要的上下文列表。 */
  static boolean shouldShowMarketWatch(WorkspaceId workspace) {
    return workspace == WorkspaceId.MARKETS
        || workspace == WorkspaceId.INSTRUMENT
        || workspace == WorkspaceId.COMPANY_RESEARCH;
  }

  void refreshWorkstationRegions() {
    long startedNanos = System.nanoTime();
    try {
      session().workstationChartVisible = false;
      session().workstationChartInstrumentId = null;
      session().workstationChartWidth = 0f;
      if (workstationShowMarketWatch
          && (session().marketRegionRebuildRequested || !updateWorkstationMarketRows())) {
        rebuildWorkstationRegion(WorkstationRegionId.MARKET);
        session().marketRegionRebuildRequested = false;
      }
      refreshWorkstationQuoteRegion();
      if (session().navigation.current() == WorkspaceId.INSTRUMENT) {
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
      } else if (session().navigation.current() == WorkspaceId.MARKETS
          || isSecondaryWorkspace(session().navigation.current())) {
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
      } else {
        beginWorkstationRegion(WorkstationRegionId.CHART);
      }
      rebuildWorkstationRegion(WorkstationRegionId.TICKET);
      activeWorkstationRegion = null;
    } finally {
      RuntimePerformanceTelemetryV1.recordUiStage(
          RuntimeUiStageV1.REGION_REBUILD, Math.max(0L, System.nanoTime() - startedNanos));
    }
  }

  void createWorkstationRegions() {
    workstationRegions.clear();
    TradingWorkstationLayoutV1.Bounds header = workstationLayout.header();
    TradingWorkstationLayoutV1.Bounds market = workstationLayout.marketWatch();
    TradingWorkstationLayoutV1.Bounds quote = workstationLayout.quote();
    TradingWorkstationLayoutV1.Bounds chart = workstationLayout.chart();
    addWorkstationRegion(
        WorkstationRegionId.HEADER, header.x(), header.y(), header.width(), header.height());
    if (workstationShowMarketWatch) {
      addWorkstationRegion(
          WorkstationRegionId.MARKET, market.x(), market.y(), market.width(), market.height());
    }
    if (quote.width() > 0f && quote.height() > 0f) {
      addWorkstationRegion(
          WorkstationRegionId.QUOTE, quote.x(), quote.y(), quote.width(), quote.height());
    }
    addWorkstationRegion(
        WorkstationRegionId.CHART, chart.x(), chart.y(), chart.width(), chart.height());
    if (workstationShowInspector && workstationInspectorBounds != null) {
      addWorkstationRegion(
          WorkstationRegionId.TICKET,
          workstationInspectorBounds.x(),
          workstationInspectorBounds.y(),
          workstationInspectorBounds.width(),
          workstationInspectorBounds.height());
    }
  }

  void addWorkstationRegion(WorkstationRegionId id, float x, float y, float width, float height) {
    WorkstationRegionPlugin plugin = new WorkstationRegionPlugin(id, null, 0f);
    CustomPanelAPI panel =
        workstationContent.createCustomPanel(
            Math.max(1f, scaled(width)), Math.max(1f, scaled(height)), plugin);
    workstationContent.addComponent(panel).inTL(scaled(x), scaled(y));
    workstationRegions.put(id, new WorkstationRegion(id, panel, plugin, x, y, width));
  }

  void beginWorkstationRegion(WorkstationRegionId id) {
    WorkstationRegion region = workstationRegions.get(id);
    if (region == null) {
      activeWorkstationRegion = null;
      return;
    }
    positionHitRouter.clearOwner(UiPositionHitRouterV1.LayerV1.BASE, id);
    if (id == WorkstationRegionId.QUOTE) {
      clearContextHeaderView();
      quotePanelState = null;
    }
    region.clear();
    activeWorkstationRegion = region;
  }

  void buildWorkstationHeader(float width) {
    TradingWorkstationLayoutV1.Bounds bounds = workstationLayout.header();
    StarsectorBitmapFontV1.prepare("insignia15LTaa");
    StarsectorBitmapFontV1.prepare("default12");
    StarsectorBitmapFontV1.prepare("default12bold");
    StarsectorBitmapFontV1.prepare("default11");
    StarsectorBitmapFontV1.prepare("default10");
    StarsectorBitmapFontV1.prepare("default9");
    StarsectorBitmapFontV1.prepare("default8");
    StarsectorBitmapFontV1.prepare("default8bold");
    if (workstationHeaderNavigation == null) {
      workstationHeaderNavigation = workstationHeaderNavigation();
    }
    workstationHeaderView =
        new TradingWorkstationHeaderViewV1(
            Math.max(1, Math.round(bounds.width())),
            Math.max(1, Math.round(bounds.height())),
            workstationHeaderContent(workstationHeaderNavigation));
    // 几何由 HeaderView 按真实标签宽度解析后回传，英文 62px 与中文 55px 导航项使用同一权威值，
    // 不再让壳层预计算一套中文尺寸而让悬停/命中区与 retained 树漂移。
    workstationHeaderLayout = workstationHeaderView.headerLayout();
    workstationHeaderView.setHoveredSlot(hoveredHeaderSlot);
    workstationHeaderUiRoot = attachDataChainHealth(new UiRoot(workstationHeaderView));
    workstationNavigationView = workstationHeaderView.navigationView();
    if (navigationSlideFromWorkspace != null) {
      int previous = primaryWorkspaceIndex(navigationSlideFromWorkspace);
      int current = primaryWorkspaceIndex(session().navigation.current());
      if (previous >= 0 && current >= 0 && previous != current) {
        workstationNavigationView.setPrimarySelectionSlide(previous, navigationSlideStartNanos);
      }
      navigationSlideFromWorkspace = null;
      navigationSlideStartNanos = Long.MIN_VALUE;
    }
    for (Button button : workstationNavigationView.buttons()) {
      workstationHeaderUiRoot.registerFocusTarget(button);
    }
    if (workstationHeaderView.portholeButton() != null) {
      workstationHeaderUiRoot.registerFocusTarget(workstationHeaderView.portholeButton());
    }
    workstationHeaderUiRoot.registerFocusTarget(workstationHeaderView.closeButton());
    workstationHeaderLayoutDirty = true;
  }

  void clearWorkstationNavigationView() {
    workstationNavigationView = null;
  }

  static int primaryWorkspaceIndex(WorkspaceId workspace) {
    if (workspace == null) {
      return -1;
    }
    if (workspace == WorkspaceId.INSTRUMENT) {
      return 0;
    }
    if (workspace == WorkspaceId.MARKETS) {
      return 1;
    }
    if (workspace == WorkspaceId.ORDERS) {
      return 2;
    }
    if (workspace == WorkspaceId.ACCOUNT) {
      return 3;
    }
    if (workspace == WorkspaceId.COMPANY_RESEARCH) {
      return 4;
    }
    return -1;
  }

  /** 行业表格只在提交快照变化时替换单元格，不重建导航按钮或工作区。 */
  void updateSectorBreadthTicker(long nowNanos) {
    if (workstationHeaderView == null) {
      return;
    }
    CommittedSnapshotV1 current = session().displaySnapshot().orElse(null);
    if (current != sectorBreadthTickerSnapshot) {
      sectorBreadthTickerSnapshot = current;
      sectorBreadthTickerEntries =
          current == null ? Collections.emptyList() : session().sectorBreadthTickerEntries(current);
      workstationHeaderView.setSectorBreadthEntries(sectorBreadthTickerEntries);
      workstationHeaderLayoutDirty = true;
    }
  }

  /** 公司研究左栏只列出具有已提交公司生命周期或正式目录候选的真实公司。 */
  void buildWorkstationCompanyList(float x, float y, float width, float height) {
    buildRetainedCompanyRail();
  }

  /** 搜索、筛选、清空与动态行共用与预览相同的 retained 轨道，不再创建旧 Tooltip 控件。 */
  void buildRetainedCompanyRail() {
    workstationMarketContent = null;
    workstationMarketButtons.clear();
    clearMarketWatchToggleView();
    workstationMarketButtonTexts.clear();
    workstationMarketNameLabels.clear();
    workstationMarketChangeLabels.clear();
    workstationMarketUniverse = Collections.emptySet();
    workstationPositionUniverse = Collections.emptySet();
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    int viewWidth = Math.max(1, Math.round(marketBounds.width()));
    int viewHeight = Math.max(1, Math.round(marketBounds.height()));
    CompanyRailContentV1 content = buildCompanyRailContent(viewHeight);
    companyRailWidth = viewWidth;
    companyRailView = new CompanyRailViewV1(viewWidth, viewHeight, content);
    companyRailUiRoot = attachDataChainHealth(new UiRoot(companyRailView));
    syncCompanyRailFocusTargets();
    companyRailLayoutDirty = true;
  }

  /** 搜索、筛选与翻页在同一个搜索框和 fixed row pool 上原地更新，不重建整个工作区。 */
  boolean refreshCompanyRailContentInPlace() {
    if (companyRailUiRoot == null
        || companyRailView == null
        || session().navigation.current() != WorkspaceId.COMPANY_RESEARCH
        || workstationLayout == null) {
      return false;
    }
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    int viewHeight = Math.max(1, Math.round(marketBounds.height()));
    String beforeInstrument = session().selectedInstrumentId;
    String beforeCatalog = session().selectedCatalogCompanyId;
    if (!companyRailView.updateContent(buildCompanyRailContent(viewHeight))) {
      return false;
    }
    syncCompanyRailFocusTargets();
    companyRailLayoutDirty = true;
    if (!Objects.equals(beforeInstrument, session().selectedInstrumentId)
        || !Objects.equals(beforeCatalog, session().selectedCatalogCompanyId)) {
      refreshWorkstationQuoteRegion();
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
      rebuildWorkstationRegion(WorkstationRegionId.TICKET);
    }
    lastWorkstationDataFingerprint = session().workstationDataFingerprint();
    return true;
  }

  /**
   * 在订单搜索输入期间只替换仪表盘内容，保持输入框节点、光标与焦点不变。
   *
   * <p>先计算新内容但不立即写入，若自动选中项因筛选变化而改变则返回 false，调用方会重建整页 并同步检查器；这样不会出现左侧已换卡片、右侧仍指向另一订单的半更新状态。
   */
  boolean refreshOrdersContentInPlace() {
    if (readOnlyDataUiRoot == null
        || !(readOnlyDataView instanceof OrdersDashboardViewV1)
        || workstationLayout == null
        || session().navigation.current() != WorkspaceId.ORDERS) {
      return false;
    }
    Optional<CommittedSnapshotV1> current = session().displaySnapshot();
    if (!current.isPresent()) {
      return false;
    }
    OrdersDashboardViewV1 view = (OrdersDashboardViewV1) readOnlyDataView;
    String beforeSelected = session().selectedOrderId;
    OrdersDashboardContentV1 next =
        ordersDashboardContent(
            current.get(), Math.max(1, Math.round(workstationLayout.chart().height())));
    if (!Objects.equals(beforeSelected, session().selectedOrderId) || !view.updateContent(next)) {
      return false;
    }
    readOnlyDataLayoutDirty = true;
    lastWorkstationDataFingerprint = session().workstationDataFingerprint();
    return true;
  }

  void syncCompanyRailFocusTargets() {
    if (companyRailUiRoot == null || companyRailView == null) {
      companyRailFocusTargets = Collections.emptyList();
      return;
    }
    TradingTextFieldV1 searchField = companyRailView.searchField();
    if (!companyRailFocusTargets.contains(searchField)) {
      companyRailUiRoot.registerFocusTarget(searchField);
    }
    List<UiNode> next = companyRailView.focusTargets();
    Set<UiNode> previousSet = new HashSet<UiNode>(companyRailFocusTargets);
    Set<UiNode> nextSet = new HashSet<UiNode>(next);
    for (UiNode target : previousSet) {
      if (!nextSet.contains(target)) {
        companyRailUiRoot.unregisterFocusTarget(target);
      }
    }
    for (UiNode target : next) {
      if (!previousSet.contains(target)) {
        companyRailUiRoot.registerFocusTarget(target);
      }
    }
    companyRailFocusTargets = next;
  }

  void buildWorkstationMarketList(float x, float y, float width, float height) {
    if (!session().isAssetFilterVisible(session().assetFilter)) {
      session().assetFilter = AssetFilter.STOCKS;
    }
    if (session().assetFilter != AssetFilter.FUTURES) {
      buildRetainedMarketRail();
      return;
    }
    TooltipMakerAPI markets = addWorkstationElement(x, y, width, height, false, false);
    markets.setForceProcessInput(true);
    markets.setButtonFontDefault();
    workstationMarketContent = markets;
    workstationMarketButtons.clear();
    clearMarketWatchToggleView();
    workstationMarketButtonTexts.clear();
    workstationMarketNameLabels.clear();
    workstationMarketChangeLabels.clear();
    workstationMarketUniverse = Collections.emptySet();
    workstationPositionUniverse = Collections.emptySet();
    markets.setBgAlpha(0f);
    addWorkstationTextAt(
        x,
        y,
        Math.max(80f, width - 128f),
        18f,
        session().label("sxb.ui.workstation.market_watch", "MARKET WATCH"),
        WORKSTATION_TEXT,
        true);
    float tabGap = 1f;
    int visibleFilterCount = 0;
    for (AssetFilter filter : AssetFilter.values()) {
      if (session().isAssetFilterVisible(filter)) {
        visibleFilterCount++;
      }
    }
    float tabWidth =
        Math.max(
            34f,
            (width - 12f - tabGap * Math.max(0, visibleFilterCount - 1))
                / Math.max(1, visibleFilterCount));
    float tabX = x;
    for (AssetFilter filter : AssetFilter.values()) {
      if (!session().isAssetFilterVisible(filter)) {
        continue;
      }
      addWorkstationButtonAt(
          tabX,
          y + 24f,
          tabWidth,
          18f,
          session().assetFilterText(filter),
          TradingTerminalSessionController.OPTION_ASSET_FILTER_PREFIX + filter.name(),
          session().assetFilter == filter ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
          session().assetFilter == filter ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
          true);
      tabX += tabWidth + tabGap;
    }
    boolean screensMarkets = session().navigation.current() == WorkspaceId.MARKETS;
    if (!screensMarkets && session().assetFilter != AssetFilter.FUTURES) {
      float controlsY = y + 45f;
      float controlGap = 3f;
      float availableWidth = WorkstationTextBudgetV1.availableWidth(width, 12f);
      String changeLabel = session().marketSortText(MarketSort.CHANGE);
      String marketCapLabel = session().marketSortText(MarketSort.MARKET_CAP);
      String factionLabel = session().productLabel("sxb.ui.market.filter.faction", "Faction", "势力");
      String periodLabel =
          session().marketPerformancePeriodText(session().marketPerformancePeriod) + " >";
      String[] labels = {changeLabel, marketCapLabel, factionLabel, periodLabel};
      float[] preferredWidths = {
        buttonWidthForText(changeLabel, 40f),
        buttonWidthForText(marketCapLabel, 40f),
        buttonWidthForText(factionLabel, 44f),
        buttonWidthForText(periodLabel, 64f)
      };
      WorkstationButtonRowLayoutV1.LayoutV1 layout =
          WorkstationButtonRowLayoutV1.fit(
              x, availableWidth, controlGap, preferredWidths, new float[] {40f, 40f, 44f, 64f});
      if (!layout.fitsMinimum()) {
        session().logUiWarning("market control row below minimum width", null);
      }
      for (int index = 0; index < labels.length; index++) {
        addWorkstationButtonAt(
            layout.position(index),
            controlsY,
            layout.width(index),
            23f,
            labels[index],
            index == 0
                ? TradingTerminalSessionController.OPTION_MARKET_SORT_CHANGE
                : index == 1
                    ? TradingTerminalSessionController.OPTION_MARKET_SORT_MARKET_CAP
                    : index == 2
                        ? TradingTerminalSessionController.OPTION_MARKET_GROUP_FACTION
                        : TradingTerminalSessionController.OPTION_MARKET_PERIOD_CYCLE,
            index == 0 && session().marketSort == MarketSort.CHANGE
                    || index == 1 && session().marketSort == MarketSort.MARKET_CAP
                    || index == 2 && session().marketGroupByFaction
                    || index == 3
                ? WORKSTATION_ACCENT
                : WORKSTATION_MUTED,
            index == 0 && session().marketSort == MarketSort.CHANGE
                    || index == 1 && session().marketSort == MarketSort.MARKET_CAP
                    || index == 2 && session().marketGroupByFaction
                    || index == 3
                ? WORKSTATION_PANEL_ALT
                : WORKSTATION_PANEL,
            true);
      }
    }
    float rowX = x + 22f;
    float rowWidth = WorkstationTextBudgetV1.availableWidth(width, 34f);
    float listHeaderY = screensMarkets ? y + 52f : y + 72f;
    float listRowsY = screensMarkets ? y + 74f : y + 92f;
    MarketWatchColumnLayoutV1.Layout headerColumns = marketWatchColumnLayout(rowWidth);
    addWorkstationPassiveTextAt(
        rowX + 2f,
        listHeaderY,
        Math.max(1f, headerColumns.nameWidth() - 4f),
        18f,
        session().label("sxb.ui.workstation.name", "NAME"),
        WORKSTATION_MUTED);
    addWorkstationPassiveTextAt(
        rowX + headerColumns.changeLeft(),
        listHeaderY,
        Math.max(1f, headerColumns.changeWidth() - 2f),
        18f,
        session().marketPerformancePeriodText(session().marketPerformancePeriod),
        WORKSTATION_MUTED);
    if (!session().displaySnapshot().isPresent()) {
      addWorkstationTextAt(
          x,
          listRowsY + 2f,
          Math.max(100f, width - 12f),
          18f,
          session()
              .label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_MUTED,
          false);
      return;
    }
    CommittedSnapshotV1 current = session().displaySnapshot().get();
    session().ensureSelectedMarket(current);
    workstationMarketUniverse =
        Collections.unmodifiableSet(new TreeSet<String>(current.markets().keySet()));
    workstationPositionUniverse = session().heldInstrumentIds(current);
    List<String> allIds = session().marketIdsForWatchlist(current);
    int pageCapacity = marketRowCapacity(height + (screensMarkets ? 20f : 0f));
    int pageCount = marketPageCount(allIds, pageCapacity);
    session().marketPage = Math.max(0, Math.min(session().marketPage, pageCount - 1));
    List<String> visibleIds =
        new ArrayList<String>(
            TradingListWindowV1.page(allIds, session().marketPage, Math.max(1, pageCapacity)));
    List<WatchlistToggleViewV1.Item> toggleItems =
        new ArrayList<WatchlistToggleViewV1.Item>(visibleIds.size());
    if (pageCount > 1) {
      float pageControlX = x + width - 120f;
      addWorkstationButtonAt(
          pageControlX,
          y,
          22f,
          18f,
          "<",
          TradingTerminalSessionController.OPTION_MARKET_PREVIOUS_PAGE,
          session().marketPage > 0 ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
          session().marketPage > 0 ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
          session().marketPage > 0);
      addWorkstationTextAt(
          pageControlX + 25f,
          y,
          44f,
          18f,
          (session().marketPage + 1) + "/" + pageCount,
          WORKSTATION_MUTED,
          false);
      addWorkstationButtonAt(
          pageControlX + 75f,
          y,
          22f,
          18f,
          ">",
          TradingTerminalSessionController.OPTION_MARKET_NEXT_PAGE,
          session().marketPage + 1 < pageCount ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
          session().marketPage + 1 < pageCount ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
          session().marketPage + 1 < pageCount);
    }
    if (visibleIds.isEmpty()) {
      addWorkstationTextAt(
          x,
          listRowsY + 2f,
          Math.max(100f, width - 12f),
          18f,
          session().assetFilterEmptyText(),
          WORKSTATION_MUTED,
          false);
      return;
    }
    for (int rowIndex = 0; rowIndex < visibleIds.size(); rowIndex++) {
      String instrumentId = visibleIds.get(rowIndex);
      FillStagedCommitMarketStateV1 market = current.markets().get(instrumentId);
      MarketWatchColumnLayoutV1.Layout columns = marketWatchColumnLayout(rowWidth);
      String name =
          markets.shortenString(
              session().marketWatchNameText(instrumentId), Math.max(1f, columns.nameWidth() - 4f));
      String change =
          markets.shortenString(
              session().marketWatchChangeText(current, instrumentId, market),
              Math.max(1f, columns.changeWidth() - 2f));
      if (name == null || name.isEmpty()) {
        name = session().marketWatchNameText(instrumentId);
      }
      if (change == null || change.isEmpty()) {
        change = "-";
      }
      Color rowColor =
          instrumentId.equals(session().selectedInstrumentId)
              ? WORKSTATION_ACCENT
              : marketChangeColor(current, instrumentId, market);
      boolean watched = session().watchlistInstrumentIds.contains(instrumentId);
      // 加号和减号使用共享叶子与动作；透明 ButtonAPI 不再承担第二套视觉或命中。
      toggleItems.add(
          new WatchlistToggleViewV1.Item(
              instrumentId,
              Math.max(0, Math.round(x - workstationLayout.marketWatch().x())),
              Math.max(
                  0,
                  Math.round(
                      y - workstationLayout.marketWatch().y() + (listRowsY - y) + rowIndex * 22f)),
              20,
              21,
              watched ? GlyphButton.Kind.MINUS : GlyphButton.Kind.PLUS,
              (watched ? WORKSTATION_INFO : WORKSTATION_MUTED).getRGB(),
              true,
              () -> session().toggleWatchlistInstrument(instrumentId)));
      ButtonAPI button =
          addWorkstationListRowButtonAt(
              x + 22f,
              listRowsY + rowIndex * 22f,
              rowWidth,
              21f,
              "",
              TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId,
              rowColor,
              instrumentId.equals(session().selectedInstrumentId),
              rowIndex);
      button.setChecked(instrumentId.equals(session().selectedInstrumentId));
      button.setQuickMode(true);
      workstationMarketButtons.put(instrumentId, button);
      LabelAPI nameLabel =
          addWorkstationPassiveTextAt(
              rowX + 2f,
              listRowsY + rowIndex * 22f,
              Math.max(1f, columns.nameWidth() - 4f),
              21f,
              name,
              rowColor);
      applyMarketWatchNameHighlight(nameLabel, name, instrumentId);
      LabelAPI changeLabel =
          addWorkstationPassiveTextAt(
              rowX + columns.changeLeft(),
              listRowsY + rowIndex * 22f,
              Math.max(1f, columns.changeWidth() - 2f),
              21f,
              change,
              rowColor);
      workstationMarketNameLabels.put(instrumentId, nameLabel);
      workstationMarketChangeLabels.put(instrumentId, changeLabel);
      workstationMarketButtonTexts.put(instrumentId, name + "\u0000" + change);
    }
    installMarketWatchToggleView(toggleItems);
  }

  /** 股票侧自选轨道直接消费与预览相同的 retained 内容规格，不创建旧行按钮或 GL 覆盖层。 */
  void buildRetainedMarketRail() {
    workstationMarketContent = null;
    workstationMarketButtons.clear();
    clearMarketWatchToggleView();
    workstationMarketButtonTexts.clear();
    workstationMarketNameLabels.clear();
    workstationMarketChangeLabels.clear();
    workstationMarketUniverse = Collections.emptySet();
    workstationPositionUniverse = Collections.emptySet();
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    int viewWidth = Math.max(1, Math.round(marketBounds.width()));
    int viewHeight = Math.max(1, Math.round(marketBounds.height()));
    MarketRailContentV1 content = buildMarketRailContent();
    marketRailWidth = viewWidth;
    marketRailView = new MarketRailViewV1(viewWidth, viewHeight, content);
    if (session().assetFilterSlideFrom != null) {
      int previous = marketRailFilterIndex(session().assetFilterSlideFrom);
      int current = marketRailFilterIndex(session().assetFilter);
      if (previous >= 0 && current >= 0 && previous != current) {
        marketRailView.setTabSelectionSlide(previous, session().assetFilterSlideStartNanos);
      }
      session().assetFilterSlideFrom = null;
      session().assetFilterSlideStartNanos = Long.MIN_VALUE;
    }
    marketRailUiRoot = attachDataChainHealth(new UiRoot(marketRailView));
    for (UiNode target : marketRailView.focusTargets()) {
      marketRailUiRoot.registerFocusTarget(target);
    }
    marketRailLayoutDirty = true;
  }

  static int marketRailFilterIndex(AssetFilter filter) {
    if (filter == AssetFilter.WATCHLIST) {
      return 0;
    }
    if (filter == AssetFilter.STOCKS) {
      return 1;
    }
    if (filter == AssetFilter.POSITIONS) {
      return 2;
    }
    return -1;
  }

  void installMarketWatchToggleView(List<WatchlistToggleViewV1.Item> items) {
    TradingWorkstationLayoutV1.Bounds market = workstationLayout.marketWatch();
    marketWatchToggleView =
        new WatchlistToggleViewV1(
            Math.max(1, Math.round(market.width())),
            Math.max(1, Math.round(market.height())),
            items);
    marketWatchToggleUiRoot = attachDataChainHealth(new UiRoot(marketWatchToggleView));
    for (GlyphButton button : marketWatchToggleView.buttons()) {
      marketWatchToggleUiRoot.registerFocusTarget(button);
    }
    marketWatchToggleLayoutDirty = true;
  }

  void clearMarketWatchToggleView() {
    marketWatchToggleUiRoot = null;
    marketWatchToggleView = null;
    marketWatchToggleLayoutDirty = false;
    marketRailUiRoot = null;
    marketRailView = null;
    marketRailLayoutDirty = false;
    marketRailWidth = 0;
    clearCompanyRailView();
  }

  void clearCompanyRailView() {
    companyRailUiRoot = null;
    companyRailView = null;
    companyRailLayoutDirty = false;
    companyRailWidth = 0;
    companyRailFocusTargets = Collections.emptyList();
  }

  void buildMarketScreenerView(float width, float height) {
    clearPriceChartView();
    clearReadOnlyDataView();
    clearPriceChartView();
    companyResearchUiRoot = null;
    companyResearchView = null;
    companyResearchLayoutDirty = false;
    companyResearchWidth = 0f;
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    MarketScreenerContentV1 content =
        session().displaySnapshot().isPresent()
            ? marketScreenerContent(session().displaySnapshot().get(), viewWidth, viewHeight)
            : unavailableMarketScreenerContent();
    marketScreenerWidth = viewWidth;
    marketScreenerHeight = viewHeight;
    marketScreenerView = new MarketScreenerViewV1(viewWidth, viewHeight, content);
    marketScreenerUiRoot = attachDataChainHealth(new UiRoot(marketScreenerView));
    for (UiNode target : marketScreenerView.focusTargets()) {
      marketScreenerUiRoot.registerFocusTarget(target);
    }
    marketScreenerLayoutDirty = true;
  }

  /**
   * 在行情页结构与选择状态不变时原地刷新公司/行业热力图与排行数据。
   *
   * <p>市场 tick 会持续替换 committed 快照；若每次都重建整棵 MarketScreenerViewV1，公司数量越多，
   * 分配与两层布局成本越高。这里只在同一视图模式下更新数据并返回 true；模式、工具栏、列或 分页结构变化时返回 false，由调用方回退到完整区域重建，避免保留半接线界面。
   */
  boolean updateMarketScreenerView() {
    if (marketScreenerView == null
        || marketScreenerUiRoot == null
        || marketScreenerWidth <= 0f
        || marketScreenerHeight <= 0f
        || !session().displaySnapshot().isPresent()) {
      return false;
    }
    int viewWidth = Math.max(1, Math.round(marketScreenerWidth));
    int viewHeight = Math.max(1, Math.round(marketScreenerHeight));
    MarketScreenerContentV1 next =
        marketScreenerContent(session().displaySnapshot().get(), viewWidth, viewHeight);
    if (!marketScreenerView.updateContent(next)) {
      return false;
    }
    marketScreenerLayoutDirty = true;
    return true;
  }

  void clearMarketScreenerView() {
    marketScreenerUiRoot = null;
    marketScreenerView = null;
    marketScreenerLayoutDirty = false;
    marketScreenerWidth = 0f;
    marketScreenerHeight = 0f;
  }

  void buildMarketInspectorView(float width, float height, CommittedSnapshotV1 current) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    ReadOnlyDataViewV1 view =
        new ReadOnlyDataViewV1(
            viewWidth, viewHeight, marketInspectorContent(current), false, "market");
    installTradingInspectorView(viewWidth, view, view.focusTargets());
  }

  void selectMarketScreenerView(int index) {
    MarketScreenerContentV1.ViewV1 requested =
        index == 0 ? MarketScreenerContentV1.ViewV1.LIST : MarketScreenerContentV1.ViewV1.HEATMAP;
    if (requested != session().marketScreenerMode) {
      buttonPressed(
          TradingTerminalSessionController.OPTION_MARKET_SCREENER_VIEW_PREFIX + requested.name());
    }
  }

  void shiftMarketScreenerPage(int delta) {
    if (!session().nativeWorkstation
        || workstationLayout == null
        || !session().displaySnapshot().isPresent()) {
      return;
    }
    CommittedSnapshotV1 snapshot = session().displaySnapshot().get();
    int pageCount =
        session()
            .marketScreenerPageCount(
                snapshot,
                Math.round(workstationLayout.chart().width()),
                Math.round(workstationLayout.chart().height()));
    int next = Math.max(0, Math.min(pageCount - 1, session().marketScreenerPage + delta));
    if (next == session().marketScreenerPage) {
      return;
    }
    session().marketScreenerPage = next;
    renderLocal();
  }

  /** 按当前页面选择共享 retained 上下文条。 */
  void buildWorkstationQuoteRegion(float x, float y, float width, float height) {
    if (width <= 0f || height <= 0f) {
      clearContextHeaderView();
      quotePanelState = null;
      return;
    }
    if (usesRetainedStockContextHeader()) {
      installContextHeaderView(
          Math.max(1, Math.round(width)),
          Math.max(1, Math.round(height)),
          stockContextHeaderContent());
      return;
    }
    if (isSecondaryWorkspace(session().navigation.current())) {
      buildSecondaryWorkspaceHeader(session().navigation.current(), x, y, width, height);
    } else if (session().navigation.current() == WorkspaceId.MARKETS) {
      buildMarketWorkspaceHeader(x, y, width, height);
    } else {
      buildWorkstationCenter(x, y, width, height);
    }
  }

  boolean usesRetainedStockContextHeader() {
    return true;
  }

  void installContextHeaderView(int viewWidth, int viewHeight, ContextHeaderContentV1 content) {
    contextHeaderWidth = viewWidth;
    contextHeaderView = new ContextHeaderViewV1(viewWidth, viewHeight, content);
    contextHeaderUiRoot = attachDataChainHealth(new UiRoot(contextHeaderView));
    for (UiNode target : contextHeaderView.focusTargets()) {
      contextHeaderUiRoot.registerFocusTarget(target);
    }
    contextHeaderLayoutDirty = true;
  }

  void clearContextHeaderView() {
    contextHeaderUiRoot = null;
    contextHeaderView = null;
    contextHeaderLayoutDirty = false;
    contextHeaderWidth = 0;
  }

  void buildWorkstationCenter(float x, float y, float width, float height) {
    TooltipMakerAPI center = addWorkstationElement(x, y, width, height, false, false);
    addWorkstationFeedback(center);
    if (!session().displaySnapshot().isPresent()) {
      center.addPara(
          session()
              .label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          8f);
      return;
    }
    CommittedSnapshotV1 current = session().displaySnapshot().get();
    session().ensureSelectedMarket(current);
    switch (session().navigation.current()) {
      case INSTRUMENT:
        if (quotePanelState == null) {
          buildStableQuotePanel(center, current, width);
        } else {
          updateStableQuotePanel(center, current, width);
        }
        break;
      case ORDERS:
      case ACCOUNT:
      case COMPANY_RESEARCH:
      case PORTHOLE:
      case DIAGNOSTICS:
        throw new IllegalStateException(
            "secondary workspace must use its dedicated page content: "
                + session().navigation.current());
      default:
        throw new IllegalStateException("unsupported workspace: " + session().navigation.current());
    }
  }

  /** 市场工作区顶部只显示当前筛选和范围，完整市场表由下方主内容承载。 */
  void buildMarketWorkspaceHeader(float x, float y, float width, float height) {
    TooltipMakerAPI ui = addWorkstationElement(x, y, width, height, false, false);
    ui.setParaSmallOrbitron();
    addFittedPara(
        ui,
        session().label("sxb.ui.nav.markets", "MARKET SCREENER").toUpperCase(Locale.ROOT),
        WORKSTATION_MUTED,
        0f);
    ui.setParaFontDefault();
    if (session().displaySnapshot().isPresent()) {
      List<String> ids =
          session().sortedMarketIdsForActiveFilter(session().displaySnapshot().get());
      addFittedPara(
          ui,
          ids.size()
              + " "
              + session().label("sxb.ui.runtime.markets", "listed instruments")
              + "   "
              + session().marketSortText(session().marketSort)
              + (session().marketGroupByFaction
                  ? " / " + session().productLabel("sxb.ui.market.filter.faction", "Faction", "势力")
                  : "")
              + "   "
              + session().marketPerformancePeriodText(session().marketPerformancePeriod)
              + "   "
              + session().assetFilterText(session().assetFilter),
          WORKSTATION_INFO,
          3f);
    } else {
      addFittedPara(
          ui,
          session()
              .label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          4f);
    }
    addWorkstationFeedback(ui);
  }

  /** 非交易工作区顶部摘要只显示该页面最关键的状态，不再复用通用交易票据。 */
  void buildSecondaryWorkspaceHeader(
      WorkspaceId workspace, float x, float y, float width, float height) {
    TooltipMakerAPI ui = addWorkstationElement(x, y, width, height, false, false);
    if (!session().displaySnapshot().isPresent()) {
      ui.setParaSmallOrbitron();
      addFittedPara(
          ui,
          session().workspaceNavigationLabel(workspace).toUpperCase(Locale.ROOT),
          WORKSTATION_MUTED,
          0f);
      ui.setParaFontDefault();
      addFittedPara(
          ui,
          session()
              .label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          4f);
      addWorkstationFeedback(ui);
      return;
    }
    CommittedSnapshotV1 current = session().displaySnapshot().get();
    switch (workspace) {
      case ORDERS:
        renderOrdersHeader(ui, current);
        break;
      case ACCOUNT:
        renderAccountHeader(ui, current);
        break;
      case COMPANY_RESEARCH:
        renderCompanyHeader(ui, current);
        break;
      case DIAGNOSTICS:
        renderDiagnosticsHeader(ui, current);
        break;
      case PORTHOLE:
        renderPortholeHeader(ui, current);
        break;
      default:
        throw new IllegalArgumentException("workspace is not a secondary page: " + workspace);
    }
    addWorkstationFeedback(ui);
  }

  /** 页面主内容使用各自的信息层级，概览、表格、风险和研究不再堆进同一列。 */
  void buildSecondaryWorkspaceContent(WorkspaceId workspace, float x, float width, float height) {
    clearPriceChartView();
    clearMarketScreenerView();
    clearReadOnlyDataView();
    if (workspace == WorkspaceId.COMPANY_RESEARCH) {
      session().ensureCompanyResearchSelection();
      buildCompanyResearchView(companyResearchTabsVisibleWidth(x, width), height);
      return;
    }
    companyResearchUiRoot = null;
    companyResearchView = null;
    companyResearchLayoutDirty = false;
    companyResearchWidth = 0f;
    if (workspace == WorkspaceId.ORDERS
        || workspace == WorkspaceId.ACCOUNT
        || workspace == WorkspaceId.PORTHOLE
        || workspace == WorkspaceId.DIAGNOSTICS) {
      float visibleWidth = companyResearchTabsVisibleWidth(x, width);
      CommittedSnapshotV1 current = session().displaySnapshot().orElse(null);
      if (workspace == WorkspaceId.PORTHOLE) {
        int viewWidth = Math.max(1, Math.round(visibleWidth));
        int viewHeight = Math.max(1, Math.round(height));
        buildRetainedPageView(
            viewWidth,
            viewHeight,
            new PortholeDeckViewV1(viewWidth, viewHeight, portholeDeckContent(current)));
        return;
      }
      if (workspace == WorkspaceId.ACCOUNT && current != null) {
        if (session().accountCalendarOpen) {
          buildRetainedPageView(
              visibleWidth,
              height,
              new AccountCalendarViewV1(
                  Math.max(1, Math.round(visibleWidth)),
                  Math.max(1, Math.round(height)),
                  accountCalendarContent(current, Math.max(1, Math.round(height)))));
        } else {
          buildRetainedPageView(
              visibleWidth,
              height,
              new AccountDashboardViewV1(
                  Math.max(1, Math.round(visibleWidth)),
                  Math.max(1, Math.round(height)),
                  accountDashboardContent(current, Math.max(1, Math.round(height)))));
        }
        return;
      }
      if (workspace == WorkspaceId.ORDERS) {
        int viewWidth = Math.max(1, Math.round(visibleWidth));
        int viewHeight = Math.max(1, Math.round(height));
        // 订单页使用专用桌面树，预览复用同一个 OrdersDashboardViewV1；
        // ReadOnlyDataView 继续只服务公司/诊断等仍为通用信息层的页面。
        buildRetainedPageView(
            viewWidth,
            viewHeight,
            new OrdersDashboardViewV1(
                viewWidth,
                viewHeight,
                current == null
                    ? unavailableOrdersDashboardContent()
                    : ordersDashboardContent(current, viewHeight)));
        return;
      }
      ReadOnlyDataContentV1 content;
      if (current == null) {
        content =
            readOnlyUnavailableContent(
                session()
                    .label(
                        "sxb.ui.runtime.unavailable",
                        "The trading service is temporarily unavailable."));
      } else if (workspace == WorkspaceId.ACCOUNT) {
        content = accountPageContent(current, Math.max(1, Math.round(height)));
      } else {
        content = diagnosticsMainContent(current);
      }
      buildReadOnlyDataView(visibleWidth, height, content, false);
      return;
    }
    throw new IllegalArgumentException("workspace is not a secondary page: " + workspace);
  }

  /** 非交易工作区右侧只放该页面的操作或专题信息。 */
  void buildSecondaryWorkspaceSide(
      WorkspaceId workspace,
      float x,
      float y,
      float width,
      float height,
      CommittedSnapshotV1 current) {
    switch (workspace) {
      case ORDERS:
        renderOrdersSidePanel(width, height, current);
        break;
      case ACCOUNT:
        buildAccountActionTicket(width, height, current);
        break;
      case COMPANY_RESEARCH:
        renderCompanySidePanel(x, y, width, height, current);
        break;
      case DIAGNOSTICS:
        renderDiagnosticsSidePanel(x, y, width, height, current);
        break;
      case PORTHOLE:
        renderPortholeSidePanel(x, y, width, height, current);
        break;
      default:
        throw new IllegalArgumentException("workspace is not a secondary page: " + workspace);
    }
  }

  /** 底部活动区按页面职责显示成交、委托、公司状态或诊断摘要。 */
  void addWorkstationFeedback(TooltipMakerAPI ui) {
    if (session().feedback != null && !session().feedback.isEmpty()) {
      addFittedPara(
          ui,
          session().feedback,
          session().feedbackError ? WORKSTATION_ACCENT : session().directionBuy,
          4f);
    }
  }

  void renderOrdersHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    ui.setParaFontDefault();
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    int buys = context == null ? 0 : context.activeBuyOrderCount;
    int sells = context == null ? 0 : context.activeSellOrderCount;
    addFittedPara(
        ui,
        session().label("sxb.ui.nav.orders", "ORDER MANAGEMENT").toUpperCase(Locale.ROOT)
            + "  |  "
            + snapshot.activeOrders().size()
            + " "
            + session().label("sxb.ui.orders.active_count", "active")
            + "   "
            + snapshot.terminalOrders().size()
            + " "
            + session().label("sxb.ui.orders.history", "history")
            + "   "
            + session().label("sxb.ui.ticket.buy", "BUY")
            + " "
            + buys
            + "   "
            + session().label("sxb.ui.ticket.sell", "SELL")
            + " "
            + sells
            + "   "
            + snapshot.account().recentFills().size()
            + " "
            + session().label("sxb.ui.orders.fills", "fills"),
        WORKSTATION_INFO,
        2f);
    addFittedPara(
        ui,
        session().label("sxb.ui.runtime.reserved", "RESERVED")
            + " "
            + session().money(snapshot.account().orderReserved().minorUnits())
            + "   "
            + session().label("sxb.ui.runtime.cash_balance", "Cash balance")
            + " "
            + session().money(snapshot.account().cashFree().minorUnits())
            + "   "
            + session().label("sxb.ui.runtime.risk", "RISK")
            + " "
            + session().riskStateText(snapshot),
        riskStateColor(snapshot),
        2f);
  }

  void renderAccountHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    if (session().accountCalendarOpen) {
      renderAccountCalendarHeader(ui, snapshot);
      return;
    }
    CashTradingAccountReadViewV1 account = snapshot.account();
    TradingRuntimeSessionV1.SessionWorkstationContextV1 context =
        session().sessionWorkstationContext(snapshot);
    String netAssetsText =
        context != null && context.hasNetAssets
            ? session().money(context.netAssetsMinorUnits)
            : "-";
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        session().label("sxb.ui.nav.account", "PORTFOLIO & RISK")
            + "  |  "
            + session().label("sxb.ui.account.net_assets", "NET ASSETS")
            + "  "
            + netAssetsText
            + "   "
            + session().label("sxb.ui.runtime.available_to_withdraw", "WITHDRAWABLE")
            + " "
            + session().money(snapshot.availableToWithdrawMinorUnits()),
        WORKSTATION_ACCENT,
        0f);
    String margin = session().marginRatioText(session().sessionPresenterProjection(snapshot));
    addFittedPara(
        ui,
        session().label("sxb.ui.runtime.cash_balance", "Cash balance")
            + " "
            + session().money(account.cash().minorUnits())
            + "   "
            + session().label("sxb.ui.runtime.reserved", "RESERVED")
            + " "
            + session().money(account.orderReserved().minorUnits())
            + "   "
            + session().label("sxb.ui.runtime.position_value", "POSITION VALUE")
            + " "
            + session().money(snapshot.positionValueMinorUnits())
            + "   "
            + session().label("sxb.ui.risk.dashboard", "RISK")
            + " "
            + session().riskStateText(snapshot)
            + "   "
            + session().label("sxb.ui.risk.margin_ratio_short", "Margin")
            + " "
            + margin,
        WORKSTATION_TEXT,
        2f);
    if (snapshot.riskResult().isPresent() && snapshot.riskResult().get().snapshot().isPresent()) {
      StockRiskSnapshotV1 risk = snapshot.riskResult().get().snapshot().get();
      if (risk.loan().isPositive() || risk.debt().isPositive() || risk.payable().isPositive()) {
        addFittedPara(
            ui,
            session().label("sxb.ui.risk.loan", "Margin loan")
                + " "
                + session().money(risk.loan().minorUnits())
                + "   "
                + session().label("sxb.ui.risk.debt", "Unsecured debt")
                + " "
                + session().money(risk.debt().minorUnits())
                + "   "
                + session().label("sxb.ui.risk.payable", "Payable")
                + " "
                + session().money(risk.payable().minorUnits())
                + "   "
                + session().label("sxb.ui.runtime.available_margin", "Available margin")
                + " "
                + session().money(risk.availableMargin().minorUnits()),
            WORKSTATION_TEXT,
            2f);
      }
    }
  }

  /** 全屏交易日历使用与主视图一致的周期和指标模式生成两行上下文摘要。 */
  void renderAccountCalendarHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    long today = session().accountCalendarToday();
    normalizeAccountCalendarWindow(today);
    boolean year = session().accountCalendarScope == AccountCalendarScopeV1.YEAR;
    boolean percent = session().accountCalendarMetric == AccountCalendarMetricV1.PERCENT;
    long cycle = Math.max(0L, session().accountCalendarCycle);
    int month = Math.max(1, Math.min(12, session().accountCalendarMonth));
    long start = year ? cycle * 360L : cycle * 360L + (month - 1L) * 30L;
    long end = year ? start + 360L : start + 30L;
    long net = accountPeriodNetMinor(snapshot, start, end);
    SessionWorkstationContextV1 context = session().sessionWorkstationContext(snapshot);
    long netAssets = context != null && context.hasNetAssets ? context.netAssetsMinorUnits : 0L;
    long base = accountReturnBaseMinor(netAssets, net);
    String period =
        year
            ? String.format(
                Locale.ROOT,
                session().label("sxb.ui.account.calendar.year_title", "%s Year"),
                cycle)
            : String.format(
                Locale.ROOT,
                session().label("sxb.ui.account.calendar.month_title", "%s-%s"),
                cycle,
                month);
    String total = formatAccountSignedMinor(net, percent, base, false) + (percent ? "" : " cr");
    addFittedPara(
        ui,
        session().label("sxb.ui.account.calendar.title", "Trading calendar")
            + "  |  "
            + period
            + "   "
            + (year
                ? session().label("sxb.ui.account.calendar.year_total", "Year to date")
                : session().label("sxb.ui.account.calendar.month_total", "Month to date"))
            + " "
            + total,
        WORKSTATION_ACCENT,
        0f);
    int up = 0;
    int down = 0;
    for (AccountDailyHistoryEntryV1 entry : snapshot.account().dailyHistory()) {
      if (entry.gameDay() >= start && entry.gameDay() < end) {
        if (entry.netPnlMinorDelta() > 0L) {
          up++;
        } else if (entry.netPnlMinorDelta() < 0L) {
          down++;
        }
      }
    }
    int active = up + down;
    String winRate =
        active <= 0 ? "0.0%" : String.format(Locale.ROOT, "%.1f%%", up * 100f / active);
    addFittedPara(
        ui,
        (year
                ? session().label("sxb.ui.account.calendar.year_scope_detail", "12 months")
                : session().label("sxb.ui.account.calendar.month_scope_detail", "30 days"))
            + "   "
            + session().label("sxb.ui.account.calendar.up_days", "Up sessions")
            + " "
            + up
            + " / "
            + session().label("sxb.ui.account.calendar.down_days", "Down sessions")
            + " "
            + down
            + "   "
            + session().label("sxb.ui.account.calendar.win_rate_short", "Win")
            + " "
            + winRate,
        WORKSTATION_TEXT,
        2f);
  }

  void renderCompanyHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    ui.setParaFontDefault();
    Optional<CompanyCatalogEntryV1> catalogCompany = session().selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      renderCatalogCompanyHeader(ui, catalogCompany.get());
      return;
    }
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(snapshot);
    if (!selected.isPresent()) {
      addFittedPara(
          ui,
          session().label("sxb.ui.company.not_available", "No listed company is selected."),
          WORKSTATION_ACCENT,
          4f);
      return;
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = session().companyForInstrumentPresentation(instrumentId);
    String companyName = session().instrumentDisplayName(instrumentId);
    String headerText =
        session()
                .label("sxb.ui.context.company_research", "COMPANY RESEARCH")
                .toUpperCase(Locale.ROOT)
            + "  |  "
            + companyName;
    LabelAPI header = addFittedPara(ui, headerText, WORKSTATION_ACCENT, 0f);
    applyCompanyNameHighlight(
        header,
        header.getText(),
        headerText,
        companyName,
        session().companyNameColor(instrumentId));
    ViewV1 sessionReturn =
        session().currentSessionReturnSummary(snapshot, instrumentId, selected.get());
    ViewV1 periodReturn = session().marketReturnSummary(snapshot, instrumentId, selected.get());
    addFittedPara(
        ui,
        session().label("sxb.ui.workstation.last", "LAST")
            + " "
            + TradingTerminalSessionController.priceText(selected.get().snapshot().cleanMark())
            + "   "
            + session().label("sxb.ui.company.session_change", "SESSION")
            + " "
            + session().marketReturnText(sessionReturn)
            + "   "
            + session().marketPerformancePeriodText(session().marketPerformancePeriod)
            + " "
            + session().marketReturnText(periodReturn)
            + "   "
            + session().label("sxb.ui.runtime.bid", "BID")
            + " "
            + TradingTerminalSessionController.priceText(selected.get().snapshot().bid())
            + "   "
            + session().label("sxb.ui.runtime.ask", "ASK")
            + " "
            + TradingTerminalSessionController.priceText(selected.get().snapshot().ask())
            + (company == null
                ? "   "
                    + session()
                        .label("sxb.ui.company.not_available", "Company identity is unavailable.")
                : "   "
                    + session().label("sxb.ui.company.faction", "FACTION")
                    + " "
                    + session().factionDisplayName(company.identity().factionId())
                    + "   "
                    + session().label("sxb.ui.company.industry", "INDUSTRY")
                    + " "
                    + session().sectorDisplayName(company.identity().normalizedSector())
                    + "   "
                    + session().label("sxb.ui.company.lifecycle_status", "STATUS")
                    + " "
                    + session().companyLifecycleText(company.instrumentLifecycle())),
        marketChangeColor(snapshot, instrumentId, selected.get()),
        2f);
  }

  void renderCatalogCompanyHeader(TooltipMakerAPI ui, CompanyCatalogEntryV1 entry) {
    ui.setParaFontDefault();
    String companyName =
        session().catalogCompanyDisplayName(entry, session().localization.requestedLocale());
    String headerText =
        session()
                .label("sxb.ui.context.company_research", "COMPANY RESEARCH")
                .toUpperCase(Locale.ROOT)
            + "  |  "
            + companyName;
    LabelAPI header = addFittedPara(ui, headerText, WORKSTATION_ACCENT, 0f);
    applyCompanyNameHighlight(
        header,
        header.getText(),
        headerText,
        companyName,
        session().catalogCompanyNameColor(entry));
    addFittedPara(
        ui,
        session().productLabel("sxb.ui.company.faction", "FACTION", "势力")
            + " "
            + session().factionDisplayName(entry.factionId())
            + "   "
            + session().productLabel("sxb.ui.company.industry", "INDUSTRY", "行业")
            + " "
            + session().companyCategoryDisplayName(entry.categoryId())
            + "   "
            + session().productLabel("sxb.ui.company.lifecycle_status", "STATUS", "状态")
            + " "
            + session().catalogCompanyStatusText(entry),
        WORKSTATION_INFO,
        2f);
  }

  void renderDiagnosticsHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    PersistenceStatusSummaryV1 status = session().safePersistenceStatus();
    ui.setParaSmallOrbitron();
    addFittedPara(
        ui,
        session().label("sxb.ui.nav.diagnostics", "SYSTEM DIAGNOSTICS").toUpperCase(Locale.ROOT),
        WORKSTATION_MUTED,
        0f);
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        session()
                .label(
                    status.writeAllowed()
                        ? "sxb.ui.diagnostic.overall.ok"
                        : "sxb.ui.diagnostic.overall.blocked",
                    status.writeAllowed() ? "SYSTEM HEALTHY" : "SYSTEM BLOCKED")
            + " "
            + session().label("sxb.ui.runtime.generation", "GEN")
            + " "
            + TradingTerminalSessionController.shortId(
                snapshot.observation().generationId().value())
            + "   "
            + session().label("sxb.ui.runtime.markets", "MARKETS")
            + " "
            + snapshot.markets().size()
            + "   "
            + session().label("sxb.ui.orders.section", "ORDERS")
            + " "
            + snapshot.activeOrders().size()
            + "   "
            + session().label("sxb.ui.runtime.positions", "POSITIONS")
            + " "
            + snapshot.positionLots().size(),
        status.writeAllowed() ? WORKSTATION_INFO : WORKSTATION_ACCENT,
        2f);
  }

  /** 观景台旧 Tooltip 头部的 fail-safe 路径；正常生产始终使用 retained ContextHeader。 */
  void renderPortholeHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    ui.setParaSmallOrbitron();
    addFittedPara(
        ui,
        session().label("sxb.ui.context.porthole", "VIEWING DECK").toUpperCase(Locale.ROOT),
        WORKSTATION_MUTED,
        0f);
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        StarsectorCampaignTime.gameDate(snapshot.observation().dayId())
            + "   "
            + session().label("sxb.ui.runtime.risk", "Risk")
            + " "
            + session().riskStateText(snapshot),
        WORKSTATION_INFO,
        2f);
  }

  void buildReadOnlyDataView(
      float width, float height, ReadOnlyDataContentV1 content, boolean allowPorthole) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    String chainSurfaceHint =
        session().navigation.current() == WorkspaceId.PORTHOLE ? "porthole" : "";
    buildRetainedPageView(
        viewWidth,
        viewHeight,
        new ReadOnlyDataViewV1(viewWidth, viewHeight, content, allowPorthole, chainSurfaceHint));
  }

  /**
   * 安装任意生产 retained 主页面，并统一建立数据链观察器、焦点目标和布局脏标记。
   *
   * <p>订单、账户、行情等页面不再迫使宿主识别具体 View 类型；它们只需实现 {@link RetainedPageViewV1}，后续替换页面架构不会再次改动状态与输入路由。
   */
  void buildRetainedPageView(float width, float height, RetainedPageViewV1 view) {
    if (!(view instanceof UiNode)) {
      throw new IllegalArgumentException("retained page view must also be a UiNode");
    }
    UiNode node = (UiNode) view;
    readOnlyDataWidth = Math.max(1, Math.round(width));
    readOnlyDataView = view;
    readOnlyDataUiRoot = attachDataChainHealth(new UiRoot(node));
    for (UiNode target : view.focusTargets()) {
      readOnlyDataUiRoot.registerFocusTarget(target);
    }
    if (view instanceof OrdersDashboardViewV1
        && ((OrdersDashboardViewV1) view).searchShouldFocus()) {
      // 搜索输入触发的完整重建只在原先确实聚焦搜索框时恢复焦点，普通过日刷新不会抢占玩家焦点。
      readOnlyDataUiRoot.requestFocus(((OrdersDashboardViewV1) view).searchField());
    }
    readOnlyDataLayoutDirty = true;
  }

  void buildStaleInspectorView(float width, float height, CommittedSnapshotV1 snapshot) {
    clearTradingInspectorView();
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    staleInspectorWidth = viewWidth;
    staleInspectorView =
        new ReadOnlyDataViewV1(viewWidth, viewHeight, staleInspectorContent(snapshot));
    staleInspectorUiRoot = attachDataChainHealth(new UiRoot(staleInspectorView));
    for (UiNode target : staleInspectorView.focusTargets()) {
      staleInspectorUiRoot.registerFocusTarget(target);
    }
    staleInspectorLayoutDirty = true;
  }

  void buildTradingPanelView(
      float width, float height, TradingFormContentV1 content, int padding, int gap) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    TradingPanelViewV1 view = new TradingPanelViewV1(viewWidth, viewHeight, content, padding, gap);
    installTradingInspectorView(viewWidth, view, view.focusTargets());
  }

  void buildTradingTicketView(float width, float height, TradingTicketViewV1.Content content) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    TradingTicketViewV1 view = new TradingTicketViewV1(viewWidth, viewHeight, content);
    activeTradingTicketView = view;
    installTradingInspectorView(viewWidth, view, view.focusTargets());
  }

  void installTradingInspectorView(int viewWidth, UiNode view, List<UiNode> focusTargets) {
    clearStaleInspectorView();
    tradingInspectorWidth = viewWidth;
    tradingInspectorView = view;
    tradingInspectorUiRoot = attachDataChainHealth(new UiRoot(view));
    for (UiNode target : focusTargets) {
      tradingInspectorUiRoot.registerFocusTarget(target);
    }
    tradingInspectorLayoutDirty = true;
  }

  void clearReadOnlyDataView() {
    readOnlyDataUiRoot = null;
    readOnlyDataView = null;
    readOnlyDataLayoutDirty = false;
    readOnlyDataWidth = 0f;
  }

  void clearStaleInspectorView() {
    staleInspectorUiRoot = null;
    staleInspectorView = null;
    staleInspectorLayoutDirty = false;
    staleInspectorWidth = 0f;
  }

  void clearTradingInspectorView() {
    tradingInspectorUiRoot = null;
    tradingInspectorView = null;
    activeTradingTicketView = null;
    tradingInspectorLayoutDirty = false;
    tradingInspectorWidth = 0f;
    workstationInspectorPortholeBounds = UiRect.EMPTY;
    workstationInspectorPortholeWorkspace = null;
  }

  void buildCompanyResearchView(float width, float height) {
    clearPriceChartView();
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    companyResearchWidth = viewWidth;
    CompanyResearchContentV1 content =
        companyResearchContent(session().displaySnapshot().orElse(null), viewHeight);
    companyResearchView =
        new CompanyResearchViewV1(
            viewWidth, viewHeight, content, this::selectCompanyResearchSection);
    if (companySectionSlideFrom != null) {
      int previous = companySectionSlideFrom.index();
      int current = session().companyResearchSection.index();
      if (previous >= 0 && current >= 0 && previous != current) {
        companyResearchView.tabs().setSelectionSlide(previous, companySectionSlideStartNanos);
      }
      companySectionSlideFrom = null;
      companySectionSlideStartNanos = Long.MIN_VALUE;
    }
    companyResearchUiRoot = attachDataChainHealth(new UiRoot(companyResearchView));
    companyNewsDetailLayerPending = !session().companyNewsDetailRowId.isEmpty();
    companyNewsDetailLayerOpened = false;
    for (UiNode target : companyResearchView.focusTargets()) {
      companyResearchUiRoot.registerFocusTarget(target);
    }
    companyResearchLayoutDirty = true;
  }

  float companyResearchTabsVisibleWidth(float x, float width) {
    float right = x + width;
    if (workstationInspectorBounds != null
        && workstationInspectorBounds.x() > x
        && workstationInspectorBounds.x() < right) {
      right = Math.max(x + 1f, workstationInspectorBounds.x() - TradingWorkstationLayoutV1.GUTTER);
    }
    return Math.max(1f, right - x);
  }

  void selectCompanyResearchSection(int index) {
    CompanyResearchSectionV1 next = CompanyResearchSectionV1.fromIndex(index);
    if (next != session().companyResearchSection) {
      companySectionSlideFrom = session().companyResearchSection;
      companySectionSlideStartNanos = System.nanoTime();
    }
    session().companyResearchSection = next;
    session().companyNewsPage = 0;
    session().companyNewsDetailRowId = "";
    session().workstationRebuildPending = session().nativeWorkstation;
  }

  void renderOrdersSidePanel(float width, float height, CommittedSnapshotV1 snapshot) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    OrdersInspectorViewV1 view =
        new OrdersInspectorViewV1(viewWidth, viewHeight, ordersInspectorContent(snapshot));
    installTradingInspectorView(viewWidth, view, view.focusTargets());
  }

  /** 公司侧栏始终说明公司行动能力状态，不能因分红 runtime 缺失留下整块空面板。 */
  void renderCompanySidePanel(
      float x, float y, float width, float height, CommittedSnapshotV1 snapshot) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    CompanyInspectorViewV1 view =
        new CompanyInspectorViewV1(viewWidth, viewHeight, companyInspectorContent(snapshot));
    installTradingInspectorView(viewWidth, view, view.focusTargets());
  }

  void renderDiagnosticsSidePanel(
      float x, float y, float width, float height, CommittedSnapshotV1 snapshot) {
    buildTradingPanelView(width, height, diagnosticsSidePanelContent(), 8, 5);
  }

  /** 观景台在正常布局中隐藏侧栏；该 legacy 入口仍保持非空且可诊断。 */
  void renderPortholeSidePanel(
      float x, float y, float width, float height, CommittedSnapshotV1 snapshot) {
    TooltipMakerAPI ui = addWorkstationElement(x, y, width, height, false, false);
    addFittedPara(
        ui, session().label("sxb.ui.context.porthole", "Observation Deck"), WORKSTATION_ACCENT, 2f);
    addFittedPara(
        ui,
        session().label("sxb.ui.porthole.caption", "Live view from the current system"),
        WORKSTATION_MUTED,
        2f);
    addWorkstationFeedback(ui);
  }

  void buildWorkstationPriceChart(float x, float y, float width, float height) {
    clearMarketScreenerView();
    clearReadOnlyDataView();
    companyResearchUiRoot = null;
    companyResearchView = null;
    companyResearchLayoutDirty = false;
    companyResearchWidth = 0f;
    chartAxisLabels = Collections.emptyList();
    chartPriceAxisLabels = Collections.emptyList();
    buildStockPriceChart(x, y, width, height);
  }

  /** 股票交易页只构建共享内容规格和 retained 树；商品旧路径不在股票-only 范围。 */
  void buildStockPriceChart(float x, float y, float width, float height) {
    clearPriceChartView();
    clearMarketScreenerView();
    clearReadOnlyDataView();
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    List<PriceChartContentV1.ActionV1> actions = priceChartActions(width);
    PriceChartContentV1.ActionV1 watchlistAction = priceChartWatchlistAction();
    session().workstationChartVisible = false;
    session().workstationChartInstrumentId = null;
    chartReadoutLabel = null;
    chartIndicatorLegendLabel = null;
    chartAxisLabels = Collections.emptyList();
    chartPriceAxisLabels = Collections.emptyList();
    if (!session().displaySnapshot().isPresent()) {
      installPriceChartView(
          viewWidth,
          createStockPriceChartView(
              viewWidth,
              viewHeight,
              stockPriceChartBuilder(null, actions, watchlistAction)
                  .emptyMessage(
                      session()
                          .label(
                              "sxb.ui.runtime.unavailable",
                              "The trading service is temporarily unavailable."))
                  .build()));
      return;
    }
    CommittedSnapshotV1 current = session().displaySnapshot().get();
    session().ensureSelectedMarket(current);
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(current);
    if (!selected.isPresent()) {
      installPriceChartView(
          viewWidth,
          createStockPriceChartView(
              viewWidth,
              viewHeight,
              stockPriceChartBuilder(null, actions, watchlistAction)
                  .emptyMessage(session().label("sxb.ui.order.no_market", "当前没有可交易市场。"))
                  .build()));
      return;
    }
    FillStagedCommitMarketStateV1 market = selected.get();
    String instrumentId = market.snapshot().instrumentId();
    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        session().projectedChartCandles(current, instrumentId);
    if (candles.isEmpty()) {
      session().chartViewport = session().chartViewport.withTotalPoints(0);
      installPriceChartView(
          viewWidth,
          createStockPriceChartView(
              viewWidth,
              viewHeight,
              stockPriceChartBuilder(instrumentId, actions, watchlistAction)
                  .emptyMessage(
                      session()
                          .label("sxb.ui.chart.collecting", "Waiting for committed market ticks."))
                  .build()));
      return;
    }
    session().ensureChartViewport(instrumentId, candles.size());
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        PriceChartOverlayProjectionV1.project(
            instrumentId,
            market.snapshot().dayId(),
            market.snapshot().tick(),
            session().chartOverlayInputs(current, instrumentId));
    PriceChartContentV1 content =
        stockPriceChartBuilder(instrumentId, actions, watchlistAction)
            .candles(candles)
            .overlays(overlays)
            .eventInputs(session().chartEventInputs(current, instrumentId))
            .tradeSummaries(chartTradeSummaries(current, instrumentId))
            .initialViewport(session().chartViewport)
            .initialPriceViewport(session().chartPriceViewport)
            .build();
    installPriceChartView(viewWidth, createStockPriceChartView(viewWidth, viewHeight, content));
  }

  PriceChartViewV1 createStockPriceChartView(int width, int height, PriceChartContentV1 content) {
    PriceChartViewV1 view = new PriceChartViewV1(width, height, content);
    if (session().chartPeriodSlideFrom != null) {
      int previous = chartPeriodToolbarIndex(session().chartPeriodSlideFrom);
      int current = chartPeriodToolbarIndex(session().chartPeriod);
      if (previous >= 0 && current >= 0 && previous != current) {
        view.setLeftSelectionSlide(previous, session().chartPeriodSlideStartNanos);
      }
      session().chartPeriodSlideFrom = null;
      session().chartPeriodSlideStartNanos = Long.MIN_VALUE;
    }
    return view;
  }

  static int chartPeriodToolbarIndex(PriceChartPeriodV1 period) {
    if (period == PriceChartPeriodV1.TICK) {
      return 0;
    }
    if (period == PriceChartPeriodV1.DAY) {
      return 1;
    }
    if (period == PriceChartPeriodV1.WEEK) {
      return 2;
    }
    if (period == PriceChartPeriodV1.MONTH) {
      return 3;
    }
    if (period == PriceChartPeriodV1.YEAR) {
      return 4;
    }
    return -1;
  }

  void buildPriceChartMessage(float x, float y, float width, float height, String message) {
    clearPriceChartView();
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    PriceChartContentV1 content =
        PriceChartContentV1.builder(priceChartCopy(PriceChartIndicatorV1.NONE, null))
            .emptyMessage(message)
            .build();
    installPriceChartView(viewWidth, new PriceChartViewV1(viewWidth, viewHeight, content));
  }

  void installPriceChartView(int viewWidth, PriceChartViewV1 view) {
    priceChartWidth = viewWidth;
    session().workstationChartWidth = Math.max(0, viewWidth);
    priceChartView = view;
    priceChartUiRoot = attachDataChainHealth(new UiRoot(view));
    for (UiNode target : view.focusTargets()) {
      priceChartUiRoot.registerFocusTarget(target);
    }
    priceChartLayoutDirty = true;
  }

  void clearPriceChartView() {
    priceChartUiRoot = null;
    priceChartView = null;
    priceChartLayoutDirty = false;
    priceChartWidth = 0;
    session().workstationChartWidth = 0f;
  }

  void buildWorkstationTicket(float x, float y, float width, float height) {
    clearStaleInspectorView();
    clearTradingInspectorView();
    Optional<CommittedSnapshotV1> displayed = session().displaySnapshot();
    if (!displayed.isPresent()) {
      TooltipMakerAPI ticket = addWorkstationElement(x, y, width, height, false, false);
      ticket.addPara(
          session()
              .label(
                  "sxb.ui.order.runtime_unavailable",
                  "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          10f);
      return;
    }
    CommittedSnapshotV1 current = displayed.get();
    if (session().isRuntimeViewStale()) {
      buildStaleInspectorView(width, height, current);
      return;
    }
    if (session().navigation.current() == WorkspaceId.MARKETS) {
      buildMarketInspectorView(width, height, current);
      return;
    }
    if (isSecondaryWorkspace(session().navigation.current())) {
      buildSecondaryWorkspaceSide(session().navigation.current(), x, y, width, height, current);
      return;
    }
    Optional<FillStagedCommitMarketStateV1> market = session().selectedMarket(current);
    if (!market.isPresent()) {
      TooltipMakerAPI ticket = addWorkstationElement(x, y, width, height, false, false);
      ticket.addPara(
          session().label("sxb.ui.order.no_market", "No committed market is available."),
          WORKSTATION_MUTED,
          10f);
      return;
    }
    if (session().navigation.current() == WorkspaceId.ACCOUNT) {
      buildAccountActionTicket(width, height, current);
      return;
    }
    buildTradeTicket(width, height, current, market.get());
  }

  /** 商品票据只从已提交 quote/book 构造，提交前必须经过 Rust preview 和确认。 */
  void buildTradeTicket(
      float width,
      float height,
      CommittedSnapshotV1 current,
      FillStagedCommitMarketStateV1 market) {
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(current);
    boolean hasDisplayedPosition = presenter.selectedPositionHasPosition;
    boolean compactHeight = height < 560f;
    // 仓位卡只按实际表格行数占用高度：五行主表、自动退出摘要、分隔线、比例与动作行
    // 合计约 208px；存在智能委托时再增加一行。剩余高度直接留给票据滚动区和舷窗，
    // 不再把卡片拉满到固定大高度后留下空白。
    int desiredPositionCardHeight =
        hasDisplayedPosition ? (presenter.activeAutoBatchCount > 0 ? 228 : 208) : 126;
    int positionCardHeight = desiredPositionCardHeight;
    String instrumentId = market.snapshot().instrumentId();
    int activeBatchCount = presenter.activeAutoBatchCount;
    boolean insufficientCashForTicket = presenter.ticketCashReservationShortfallMinorUnits > 0L;
    long cashReservationTotalMinorUnits = presenter.ticketCashReservationTotalMinorUnits;
    long cashReservationShortfallMinorUnits = presenter.ticketCashReservationShortfallMinorUnits;
    session().ensureTicketQuantityLot(market);
    session().ensureMarginPreviewForTicket(current, market);
    presenter = session().sessionPresenterProjection(current);
    boolean marginEligible =
        session().tradingSettings.marginLongEnabled()
            && session().ticketSide == TicketSide.BUY
            && session().ticketMode != TicketMode.STOP
            && session().ticketFinancing != TicketFinancing.SHORT_CLOSE;
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    if (!compactHeight) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              session()
                  .label("sxb.ui.ticket.order_ticket", "ORDER TICKET")
                  .toUpperCase(Locale.ROOT)));
    }
    blocks.add(
        TradingFormContentV1.row(
            28,
            6,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.BODY,
                TradingFormContentV1.ToneV1.TEXT,
                session().instrumentDisplayName(instrumentId),
                4f,
                100,
                UiTextAlignment.LEFT,
                session().companyNameColor(instrumentId)),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.VALUE,
                TradingFormContentV1.ToneV1.ACCENT,
                TradingTerminalSessionController.priceText(market.snapshot().cleanMark()),
                1.4f,
                70,
                UiTextAlignment.RIGHT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            session().label("sxb.ui.runtime.bid", "BID")
                + " "
                + TradingTerminalSessionController.priceText(market.snapshot().bid())
                + "  "
                + session().label("sxb.ui.runtime.ask", "ASK")
                + " "
                + TradingTerminalSessionController.priceText(market.snapshot().ask())
                + "  "
                + session().label("sxb.ui.runtime.spread", "SPREAD")
                + " "
                + (presenter.hasSelectedSpreadRaw
                    ? TradingTerminalSessionController.priceDeltaText(presenter.selectedSpreadRaw)
                    : "-")
                + "  "
                + (marginEligible && session().ticketFinancing == TicketFinancing.MARGIN_LONG
                    ? session().label("sxb.ui.runtime.available_margin", "可用保证金")
                        + " "
                        + session().ticketAvailableMarginText(current)
                    : session().label("sxb.ui.runtime.spendable_cash", "可动用现金")
                        + " "
                        + session().ticketSpendableCashText(current))));
    if (marginEligible && session().ticketFinancing == TicketFinancing.MARGIN_LONG) {
      long maximumBuyQuantity = presenter.ticketMarginPreviewBoundedMaxBuyUnits;
      String marginLine =
          session().ticketMarginPreview == null
              ? session().label("sxb.ui.runtime.reserved", "Reserved")
                  + " "
                  + session().money(current.account().orderReserved().minorUnits())
              : session().label("sxb.ui.ticket.initial_margin", "IM")
                  + " "
                  + session()
                      .money(session().ticketMarginPreview.estimatedInitialMargin().minorUnits())
                  + "  "
                  + session().label("sxb.ui.ticket.max_buy", "MAX")
                  + " "
                  + maximumBuyQuantity
                  + "  "
                  + session().label("sxb.ui.ticket.liquidation", "LIQ")
                  + " "
                  + session()
                      .ticketMarginPreview
                      .estimatedLiquidationPrice()
                      .map(TradingTerminalSessionController::priceText)
                      .orElse("-");
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              marginLine));
    } else if (!compactHeight) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              session().label("sxb.ui.runtime.reserved", "Reserved")
                  + " "
                  + session().money(current.account().orderReserved().minorUnits())));
    }
    int quoteEnd = blocks.size();
    blocks.add(
        TradingFormContentV1.row(
            30,
            5,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-buy",
                    session().label("sxb.ui.ticket.long", "Long"),
                    true,
                    session().ticketSide == TicketSide.BUY,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_BUY)),
                1f),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-sell",
                    session().label("sxb.ui.ticket.short", "Short"),
                    session().tradingSettings.shortSellingEnabled(),
                    session().ticketSide == TicketSide.SELL,
                    TradingFormContentV1.ToneV1.NEGATIVE,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_SELL)),
                1f)));
    MarginLeverageV1 effectiveLeverage = session().effectiveTicketMarginLeverage();
    String financingText;
    if (session().ticketFinancing == TicketFinancing.SHORT_OPEN) {
      financingText = session().label("sxb.ui.ticket.financing.short", "SHORT");
    } else if (session().ticketFinancing == TicketFinancing.SHORT_CLOSE) {
      financingText = session().label("sxb.ui.ticket.financing.cover", "COVER");
    } else if (marginEligible && session().ticketFinancing == TicketFinancing.MARGIN_LONG) {
      financingText =
          session().label("sxb.ui.ticket.financing.margin", "MARGIN")
              + " "
              + TradingTerminalSessionController.marginLeverageText(effectiveLeverage);
    } else {
      financingText = session().label("sxb.ui.ticket.financing.cash", "CASH");
    }
    if (marginEligible && session().ticketFinancing == TicketFinancing.MARGIN_LONG) {
      int leverageMinimum = MarginLeverageV1.MIN_HALF_UNITS;
      int leverageMaximum = session().tradingSettings.maximumMarginLeverageHalfUnits();
      int leverageSpan = leverageMaximum - leverageMinimum;
      int[] leverageMarkers =
          leverageSpan <= 0
              ? new int[] {leverageMinimum}
              : TradingSliderV1.evenMarkers(
                  leverageMinimum, leverageMaximum, Math.min(32, leverageSpan));
      blocks.add(
          TradingFormContentV1.row(
              28,
              5,
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "ticket-financing",
                      financingText,
                      true,
                      true,
                      TradingFormContentV1.ToneV1.ACCENT,
                      () ->
                          buttonPressed(
                              TradingTerminalSessionController.OPTION_TICKET_MARGIN_TOGGLE)),
                  1f,
                  96),
              TradingFormContentV1.sliderCell(
                  new TradingFormContentV1.SliderSpecV1(
                      "ticket-leverage-slider",
                      leverageMinimum,
                      leverageMaximum,
                      1,
                      effectiveLeverage.halfUnits(),
                      leverageMarkers,
                      TradingFormContentV1.ToneV1.ACCENT,
                      true,
                      this::setTicketMarginLeverageFromSlider),
                  1.7f,
                  80)));
    } else {
      blocks.add(
          TradingFormContentV1.row(
              28,
              0,
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "ticket-financing",
                      financingText,
                      marginEligible || session().ticketFinancing == TicketFinancing.MARGIN_LONG,
                      false,
                      TradingFormContentV1.ToneV1.MUTED,
                      () ->
                          buttonPressed(
                              TradingTerminalSessionController.OPTION_TICKET_MARGIN_TOGGLE)),
                  1f,
                  120)));
    }
    int directionEnd = blocks.size();
    int compactButtonHeight = TradingWorkstationMetricsV1.CONTROL_HEIGHT;
    blocks.add(
        TradingFormContentV1.row(
            compactButtonHeight,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    session().label("sxb.ui.ticket.order_type", "TYPE"),
                    0.8f,
                    36,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-mode-market",
                    session().label("sxb.ui.ticket.market", "Market"),
                    true,
                    session().ticketMode == TicketMode.MARKET,
                    session().ticketMode == TicketMode.MARKET
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () ->
                        buttonPressed(TradingTerminalSessionController.OPTION_TICKET_MODE_MARKET)),
                1f),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-mode-limit",
                    session().label("sxb.ui.ticket.limit", "Limit"),
                    true,
                    session().ticketMode == TicketMode.LIMIT,
                    session().ticketMode == TicketMode.LIMIT
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_MODE_LIMIT)),
                1f)));
    String quantityBeforeEdit = session().orderQuantityDraft;
    blocks.add(
        TradingFormContentV1.row(
            compactButtonHeight,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    session().label("sxb.ui.orders.quantity", "QTY"),
                    0.7f,
                    34,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                    new TradingFormContentV1.ActionV1(
                        "ticket-quantity-minus",
                        "-",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.MUTED,
                        () ->
                            buttonPressed(
                                TradingTerminalSessionController.OPTION_TICKET_QUANTITY_MINUS)),
                    1f,
                    TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "ticket-quantity-input",
                    session().orderQuantityDraft,
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    true,
                    new TradingFormContentV1.TextInputListenerV1() {

                      @Override
                      public void changed(String value) {
                        session().orderQuantityDraft = value == null ? "" : value;
                      }

                      @Override
                      public void submitted(String value) {
                        session().commitInlineQuantity(value, quantityBeforeEdit);
                      }

                      @Override
                      public void cancelled() {
                        session()
                            .cancelInlineDraft(
                                () -> session().orderQuantityDraft = quantityBeforeEdit);
                      }
                    },
                    StarsectorUiClipboardV1.INSTANCE),
                3f,
                TradingWorkstationMetricsV1.INPUT_MIN_WIDTH),
            TradingFormContentV1.buttonCell(
                    new TradingFormContentV1.ActionV1(
                        "ticket-quantity-plus",
                        "+",
                        true,
                        false,
                        TradingFormContentV1.ToneV1.MUTED,
                        () ->
                            buttonPressed(
                                TradingTerminalSessionController.OPTION_TICKET_QUANTITY_PLUS)),
                    1f,
                    TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)));
    blocks.add(
        TradingFormContentV1.row(
            compactButtonHeight,
            0,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-quantity-max",
                    session().label("sxb.ui.ticket.max", "MAX"),
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_TICKET_FILL_QUANTITY)),
                1f,
                120)));
    if (session().ticketMode != TicketMode.MARKET) {
      if (session().orderPriceDraft == null || session().orderPriceDraft.isEmpty()) {
        session().orderPriceDraft =
            TradingTerminalSessionController.priceText(session().defaultConditionalPrice(market));
      }
      String priceBeforeEdit = session().orderPriceDraft;
      blocks.add(
          TradingFormContentV1.row(
              compactButtonHeight,
              4,
              TradingFormContentV1.textCell(
                      TradingFormContentV1.TextRoleV1.CAPTION,
                      TradingFormContentV1.ToneV1.MUTED,
                      session().ticketMode == TicketMode.LIMIT
                          ? session().label("sxb.ui.workstation.limit_price", "LIMIT")
                          : session().label("sxb.ui.workstation.trigger_price", "TRIGGER"),
                      0.9f,
                      48,
                      UiTextAlignment.LEFT)
                  .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
              TradingFormContentV1.textFieldCell(
                  new TradingFormContentV1.TextInputSpecV1(
                      "ticket-price-input",
                      session().orderPriceDraft,
                      "0.00",
                      TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                      true,
                      new TradingFormContentV1.TextInputListenerV1() {

                        @Override
                        public void changed(String value) {
                          session().orderPriceDraft = value == null ? "" : value;
                        }

                        @Override
                        public void submitted(String value) {
                          session().commitInlinePrice(value, priceBeforeEdit);
                        }

                        @Override
                        public void cancelled() {
                          session()
                              .cancelInlineDraft(() -> session().orderPriceDraft = priceBeforeEdit);
                        }
                      },
                      StarsectorUiClipboardV1.INSTANCE),
                  2.7f,
                  TradingWorkstationMetricsV1.INPUT_MIN_WIDTH),
              TradingFormContentV1.buttonCell(
                      new TradingFormContentV1.ActionV1(
                          "ticket-price-minus",
                          "-",
                          true,
                          false,
                          TradingFormContentV1.ToneV1.MUTED,
                          () ->
                              buttonPressed(
                                  TradingTerminalSessionController.OPTION_TICKET_PRICE_MINUS)),
                      1f,
                      TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                  .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH),
              TradingFormContentV1.buttonCell(
                      new TradingFormContentV1.ActionV1(
                          "ticket-price-plus",
                          "+",
                          true,
                          false,
                          TradingFormContentV1.ToneV1.MUTED,
                          () ->
                              buttonPressed(
                                  TradingTerminalSessionController.OPTION_TICKET_PRICE_PLUS)),
                      1f,
                      TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                  .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)));
      blocks.add(
          TradingFormContentV1.row(
              compactButtonHeight,
              0,
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "ticket-price-last",
                      session().label("sxb.ui.ticket.last", "LAST"),
                      true,
                      false,
                      TradingFormContentV1.ToneV1.INFO,
                      () ->
                          buttonPressed(TradingTerminalSessionController.OPTION_TICKET_PRICE_LAST)),
                  1f,
                  120)));
    }
    int orderEnd = blocks.size();
    blocks.add(
        TradingFormContentV1.row(
            TradingWorkstationMetricsV1.CONTROL_HEIGHT,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    session().label("sxb.ui.ticket.execution", "执行"),
                    0.72f,
                    36,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-execution-auto",
                    session().label("sxb.ui.ticket.auto_batch_short", "智能执行"),
                    session().ticketMode != TicketMode.STOP,
                    session().ticketAutoBatch,
                    session().ticketAutoBatch
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_AUTO_BATCH)),
                1f,
                42),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-execution-day",
                    session().label("sxb.ui.ticket.tif.day", "DAY"),
                    true,
                    !session().ticketAutoBatch && session().orderTimeInForce == TimeInForce.DAY,
                    !session().ticketAutoBatch && session().orderTimeInForce == TimeInForce.DAY
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_TIF_DAY)),
                1f,
                38),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-execution-gtc",
                    session().label("sxb.ui.ticket.tif.gtc", "GTC"),
                    true,
                    !session().ticketAutoBatch && session().orderTimeInForce == TimeInForce.GTC,
                    !session().ticketAutoBatch && session().orderTimeInForce == TimeInForce.GTC
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_TIF_GTC)),
                1f,
                38)));
    blocks.add(
        TradingFormContentV1.row(
            20,
            4,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                marginEligible && session().ticketFinancing == TicketFinancing.MARGIN_LONG
                    ? session().label("sxb.ui.runtime.available_margin", "可用保证金")
                        + " "
                        + session().ticketAvailableMarginText(current)
                    : session().label("sxb.ui.runtime.spendable_cash", "可动用现金")
                        + " "
                        + session().ticketSpendableCashText(current),
                1f,
                80,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.INFO,
                session().label("sxb.ui.workstation.estimated_value", "预计成交额")
                    + " "
                    + session().estimatedTicketValue(market),
                1f,
                80,
                UiTextAlignment.LEFT)));
    String secondarySummary;
    if (marginEligible && session().ticketFinancing == TicketFinancing.MARGIN_LONG) {
      secondarySummary =
          session().label("sxb.ui.ticket.initial_margin", "保证金")
              + " "
              + (session().ticketMarginPreview == null
                  ? "-"
                  : session()
                      .money(session().ticketMarginPreview.estimatedInitialMargin().minorUnits()))
              + "   "
              + session().label("sxb.ui.ticket.liquidation", "强平")
              + " "
              + (session().ticketMarginPreview == null
                  ? "-"
                  : session()
                      .ticketMarginPreview
                      .estimatedLiquidationPrice()
                      .map(TradingTerminalSessionController::priceText)
                      .orElse("-"));
    } else {
      secondarySummary =
          session().label("sxb.ui.ticket.financing", "融资")
              + " "
              + (session().ticketFinancing == TicketFinancing.CASH
                  ? session().label("sxb.ui.ticket.financing.cash", "现金")
                  : session().ticketFinancing == TicketFinancing.SHORT_OPEN
                      ? session().label("sxb.ui.ticket.open_short", "开空")
                      : session().label("sxb.ui.ticket.cover_short", "回补"));
    }
    if (activeBatchCount > 0) {
      secondarySummary =
          String.format(
              Locale.ROOT,
              session()
                  .label("sxb.ui.ticket.auto_batch_active", "智能委托 %d 笔 · 剩余 %s 股 · 冻结 %s；先撤销再加单"),
              activeBatchCount,
              Long.toString(presenter.activeAutoBatchRemainingUnits),
              session().money(current.account().orderReserved().minorUnits()));
    } else if (insufficientCashForTicket) {
      long spendableCash = session().ticketSpendableCashMinorUnits(current);
      secondarySummary =
          String.format(
              Locale.ROOT,
              session().label("sxb.ui.ticket.cash_before_submit", "预计预占 %s · 可用 %s · 不足 %s"),
              session().money(cashReservationTotalMinorUnits),
              session().money(spendableCash),
              session().money(cashReservationShortfallMinorUnits));
    } else if (session().ticketAutoBatch && session().ticketMode != TicketMode.STOP) {
      secondarySummary =
          session().label("sxb.ui.ticket.auto_batch_summary", "逐日执行，每日使用不超过 10% 流动性，余额自动跨日。");
    }
    if (!compactHeight) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              secondarySummary));
    }
    int actionHeight =
        compactHeight
            ? TradingWorkstationMetricsV1.CONTROL_HEIGHT + TradingWorkstationMetricsV1.GRID
            : TradingWorkstationMetricsV1.PRIMARY_CONTROL_HEIGHT;
    String actionText;
    if (activeBatchCount > 0) {
      actionText = session().ticketSubmitText(true);
    } else if (insufficientCashForTicket) {
      actionText = session().label("sxb.ui.ticket.insufficient_cash_short", "可用现金不足");
    } else {
      actionText = session().ticketSubmitText(false);
    }
    blocks.add(
        TradingFormContentV1.row(
            actionHeight,
            0,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-submit",
                    actionText,
                    activeBatchCount == 0
                        && !insufficientCashForTicket
                        && !session().isRuntimeViewStale(),
                    true,
                    session().ticketSide == TicketSide.BUY
                        ? TradingFormContentV1.ToneV1.POSITIVE
                        : TradingFormContentV1.ToneV1.NEGATIVE,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_PREVIEW)),
                1f)));
    if (session().ticketSide == TicketSide.SELL
        && session().ticketFinancing != TicketFinancing.SHORT_OPEN) {
      String sellAllOption =
          session().ticketMode == TicketMode.MARKET
              ? TradingTerminalSessionController.OPTION_SELL_ALL_MARKET
              : session().ticketMode == TicketMode.LIMIT
                  ? TradingTerminalSessionController.OPTION_SELL_ALL_LIMIT
                  : TradingTerminalSessionController.OPTION_STOP_ALL;
      blocks.add(
          TradingFormContentV1.row(
              28,
              0,
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "ticket-sell-all",
                      session().label("sxb.ui.ticket.sell_all", "Close entire position"),
                      true,
                      false,
                      TradingFormContentV1.ToneV1.MUTED,
                      () -> buttonPressed(sellAllOption)),
                  1f)));
    }
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            session().ticketPositionLine(current, instrumentId)));
    blocks.add(tradingSignalBalanceBlock(market));
    List<TradingFormContentV1.BlockV1> groupedBlocks =
        new ArrayList<TradingFormContentV1.BlockV1>();
    groupedBlocks.add(
        TradingFormContentV1.group(
            "ticket-quote", TradingFormContentV1.ToneV1.ACCENT, blocks.subList(0, quoteEnd)));
    groupedBlocks.add(
        TradingFormContentV1.group(
            "ticket-direction",
            session().ticketSide == TicketSide.BUY
                ? TradingFormContentV1.ToneV1.POSITIVE
                : TradingFormContentV1.ToneV1.NEGATIVE,
            blocks.subList(quoteEnd, directionEnd)));
    groupedBlocks.add(
        TradingFormContentV1.group(
            "ticket-order",
            TradingFormContentV1.ToneV1.INFO,
            blocks.subList(directionEnd, orderEnd)));
    groupedBlocks.add(
        TradingFormContentV1.group(
            "ticket-action",
            TradingFormContentV1.ToneV1.ACCENT,
            blocks.subList(orderEnd, blocks.size())));
    TradingFormContentV1 card =
        positionCardContent(
            current,
            market,
            instrumentId,
            positionCardHeight,
            Math.max(1, Math.round(width - 20f)),
            presenter);
    buildTradingTicketView(
        width,
        height,
        TradingWorkstationProductionSceneV1.ticketContent(
            new TradingFormContentV1(groupedBlocks), card, positionCardHeight));
  }

  void buildAccountActionTicket(float width, float height, CommittedSnapshotV1 current) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    if (session().accountCalendarOpen) {
      AccountCalendarInspectorViewV1 view =
          new AccountCalendarInspectorViewV1(
              viewWidth, viewHeight, accountCalendarInspectorContent(current));
      installTradingInspectorView(viewWidth, view, view.focusTargets());
    } else {
      AccountInspectorViewV1 view =
          new AccountInspectorViewV1(viewWidth, viewHeight, accountInspectorContent(current));
      installTradingInspectorView(viewWidth, view, view.focusTargets());
    }
  }

  LabelAPI addWorkstationTextAt(
      float x, float y, float width, float height, String text, Color color, boolean orbitron) {
    float hostHeight = Math.max(16f, height);
    TooltipMakerAPI label = addWorkstationElement(x, y, width, hostHeight, false, false);
    if (orbitron) {
      label.setParaFontOrbitron();
    }
    int maximumLines = WorkstationTextBudgetV1.maximumLines(hostHeight, 16f);
    return label.addPara(
        fitWorkstationTextLines(label, text, Math.max(1f, width - 2f), maximumLines), color, 0f);
  }

  /** 表格列文字只负责绘制，不抢占底层行按钮的点击和滚动输入。 */
  LabelAPI addWorkstationPassiveTextAt(
      float x, float y, float width, float height, String text, Color color) {
    WorkstationRegion region = activeWorkstationRegion;
    if (region == null) {
      throw new IllegalStateException("passive workstation text requires an active region");
    }
    float hostHeight = Math.max(16f, height);
    TooltipMakerAPI holder = region.panel.createUIElement(Math.max(1f, width), hostHeight, false);
    holder.setBgAlpha(0f);
    holder.setForceProcessInput(false);
    holder.setParaFontColor(color);
    int maximumLines = WorkstationTextBudgetV1.maximumLines(hostHeight, 16f);
    LabelAPI label =
        holder.addPara(
            fitWorkstationTextLines(holder, text, Math.max(1f, width - 2f), maximumLines),
            color,
            0f);
    region.panel.addUIElement(holder).inTL(x - region.x, y - region.y);
    region.addHost(holder);
    return label;
  }

  /** 原生 Tooltip 的段落必须先按真实字体宽度截断，避免引擎自动折行后压住下一段。 */
  static LabelAPI addFittedPara(TooltipMakerAPI tooltip, String text, Color color, float spacing) {
    float width =
        tooltip.getPosition() != null && tooltip.getPosition().getWidth() > 0f
            ? tooltip.getPosition().getWidth()
            : Math.max(80f, tooltip.getWidthSoFar());
    return addFittedPara(tooltip, text, color, spacing, width);
  }

  static LabelAPI addFittedPara(
      TooltipMakerAPI tooltip, String text, Color color, float spacing, float width) {
    int maximumLines = Integer.MAX_VALUE;
    PositionAPI position = tooltip.getPosition();
    if (position != null && position.getHeight() > 0f) {
      float remainingHeight = position.getHeight() - tooltip.getHeightSoFar() - spacing - 2f;
      maximumLines = Math.max(1, Math.min(6, (int) Math.floor(remainingHeight / 16f)));
    }
    return tooltip.addPara(
        fitWorkstationTextLines(tooltip, text, Math.max(1f, width - 4f), maximumLines),
        color,
        spacing);
  }

  /** 在已拟合的行内只用公司名颜色高亮公司与完整行对应的精确片段。 */
  static void applyCompanyNameHighlight(
      LabelAPI label,
      String displayedText,
      String fullText,
      String companyName,
      int companyColorArgb) {
    if (label == null
        || displayedText == null
        || displayedText.isEmpty()
        || fullText == null
        || companyName == null
        || companyName.isEmpty()
        || (companyColorArgb >>> 24) == 0) {
      return;
    }
    String highlight = companyName;
    if (!displayedText.contains(companyName)) {
      int start = fullText.indexOf(companyName);
      if (start < 0
          || displayedText.length() <= start
          || !displayedText.startsWith(fullText.substring(0, start))) {
        return;
      }
      int end = Math.min(displayedText.length(), start + companyName.length());
      highlight = displayedText.substring(start, end);
      if (highlight.isEmpty()) {
        return;
      }
    }
    label.setHighlight(highlight);
    label.setHighlightColor(new Color(companyColorArgb, true));
  }

  void applyMarketWatchNameHighlight(LabelAPI label, String displayedName, String instrumentId) {
    applyCompanyNameHighlight(
        label,
        displayedName,
        session().marketWatchNameText(instrumentId),
        session().marketWatchCompanyName(instrumentId),
        session().companyNameColor(instrumentId));
  }

  static String fitWorkstationTextLines(
      TooltipMakerAPI tooltip, String text, float availableWidth) {
    return fitWorkstationTextLines(tooltip, text, availableWidth, Integer.MAX_VALUE);
  }

  static String fitWorkstationTextLines(
      TooltipMakerAPI tooltip, String text, float availableWidth, int maximumLines) {
    String source = text == null ? "" : text;
    if (source.isEmpty() || maximumLines <= 0) {
      return "";
    }
    String[] logicalLines = source.split("\\R", -1);
    List<String> fittedLines = new ArrayList<String>();
    boolean truncated = false;
    for (String logicalLine : logicalLines) {
      if (fittedLines.size() >= maximumLines) {
        truncated = true;
        break;
      }
      String remaining = logicalLine.trim();
      if (remaining.isEmpty()) {
        fittedLines.add("");
        continue;
      }
      while (!remaining.isEmpty() && fittedLines.size() < maximumLines) {
        if (tooltip.computeStringWidth(remaining) <= availableWidth) {
          fittedLines.add(remaining);
          remaining = "";
          break;
        }
        int fitting = fittingPrefixLength(tooltip, remaining, availableWidth);
        if (fitting <= 0) {
          fittedLines.add(ellipsizeToWidth(tooltip, remaining, availableWidth));
          remaining = "";
          truncated = true;
          break;
        }
        int preferred = preferredWrapIndex(remaining, fitting);
        String segment = remaining.substring(0, preferred).trim();
        if (segment.isEmpty()) {
          segment = remaining.substring(0, Math.max(1, fitting)).trim();
        }
        if (!segment.isEmpty()) {
          fittedLines.add(segment);
        }
        remaining = remaining.substring(Math.max(1, preferred)).trim();
      }
      if (!remaining.isEmpty()) {
        truncated = true;
        break;
      }
    }
    if (truncated && !fittedLines.isEmpty()) {
      int last = fittedLines.size() - 1;
      fittedLines.set(
          last,
          ellipsizeToWidth(tooltip, fittedLines.get(last) + "  ", Math.max(1f, availableWidth)));
    }
    StringBuilder fitted = new StringBuilder(source.length());
    for (int index = 0; index < fittedLines.size(); index++) {
      if (index > 0) {
        fitted.append('\n');
      }
      fitted.append(fittedLines.get(index));
    }
    return fitted.toString();
  }

  static int fittingPrefixLength(TooltipMakerAPI tooltip, String text, float availableWidth) {
    int low = 1;
    int high = text.length();
    int best = 0;
    while (low <= high) {
      int middle = (low + high) >>> 1;
      if (tooltip.computeStringWidth(text.substring(0, middle)) <= availableWidth) {
        best = middle;
        low = middle + 1;
      } else {
        high = middle - 1;
      }
    }
    return best;
  }

  static int preferredWrapIndex(String text, int fitting) {
    int minimum = Math.max(1, fitting / 2);
    for (int index = fitting; index >= minimum; index--) {
      char value = text.charAt(index - 1);
      if (Character.isWhitespace(value) || "，。；、,.;/：:".indexOf(value) >= 0) {
        return index;
      }
    }
    return fitting;
  }

  static String ellipsizeToWidth(TooltipMakerAPI tooltip, String text, float availableWidth) {
    String shortened = tooltip.shortenString(text, availableWidth);
    return shortened == null ? "" : shortened;
  }

  ButtonAPI addWorkstationButtonAt(
      float x,
      float y,
      float width,
      float height,
      String text,
      Object actionId,
      Color textColor,
      Color backgroundColor,
      boolean enabled) {
    boolean accentAction = textColor.equals(WORKSTATION_ACCENT);
    // 宿主 Tooltip 按钮只接受固定 Color，因此在创建按钮前按当前主题的表面与文本
    // 叠加关系重新计算可读文字色；这能覆盖黑白主题切换和语义色按钮，不把文字写死。
    int safeTextArgb =
        UiTheme.defaults()
            .colors()
            .ensureContrast(textColor.getRGB(), backgroundColor.getRGB(), 4.5d);
    Color safeTextColor = new Color(safeTextArgb, true);
    WorkstationRegion region = activeWorkstationRegion;
    if (region == null) {
      throw new IllegalStateException("workstation button requires an active region");
    }
    float hostWidth = Math.max(24f, scaled(width));
    float hostHeight = Math.max(18f, scaled(height));
    TooltipMakerAPI holder = region.panel.createUIElement(hostWidth, hostHeight, false);
    holder.setBgAlpha(0f);
    holder.setActionListenerDelegate((data, source) -> buttonPressed(data));
    holder.setButtonFontDefault();
    String sourceText = text == null ? "" : text;
    ButtonAPI button =
        holder.addButton(
            sourceText,
            actionId,
            safeTextColor,
            backgroundColor,
            Alignment.LMID,
            CutStyle.NONE,
            hostWidth,
            hostHeight,
            1f);
    button.setEnabled(enabled);
    button.setQuickMode(true);
    region.addButtonChrome(
        x,
        y,
        width,
        height,
        enabled,
        accentAction
            || textColor.equals(session().directionBuy)
            || textColor.equals(session().directionSell));
    PositionAPI position =
        region.panel.addUIElement(holder).inTL(scaled(x - region.x), scaled(y - region.y));
    region.addHost(holder);
    positionHitRouter.register(
        UiPositionHitRouterV1.LayerV1.BASE, region.id, position, actionId, enabled);
    return button;
  }

  /**
   * 列表行只提供整行命中和选中背景，不画动作按钮的矩形轮廓。
   *
   * <p>预览器把公司名和行情行表现为连续表格；如果复用动作按钮的 chrome，实机就会变成每行一个方框， 既丢失信息层级，也在 1366 宽度下形成明显的“框海”。
   */
  ButtonAPI addWorkstationListRowButtonAt(
      float x,
      float y,
      float width,
      float height,
      String text,
      Object actionId,
      Color textColor,
      boolean selected,
      int rowIndex) {
    WorkstationRegion region = activeWorkstationRegion;
    if (region == null) {
      throw new IllegalStateException("workstation list row requires an active region");
    }
    float hostWidth = Math.max(24f, scaled(width));
    float hostHeight = Math.max(18f, scaled(height));
    TooltipMakerAPI holder = region.panel.createUIElement(hostWidth, hostHeight, false);
    holder.setBgAlpha(0f);
    holder.setActionListenerDelegate((data, source) -> buttonPressed(data));
    holder.setButtonFontDefault();
    String fittedText = text == null ? "" : text;
    ButtonAPI button =
        holder.addButton(
            fittedText,
            actionId,
            textColor,
            TRANSPARENT_CONTROL,
            Alignment.LMID,
            CutStyle.NONE,
            hostWidth,
            hostHeight,
            1f);
    button.setEnabled(true);
    button.setQuickMode(true);
    region.addListRowChrome(x, y, width, height, selected, rowIndex);
    PositionAPI position =
        region.panel.addUIElement(holder).inTL(scaled(x - region.x), scaled(y - region.y));
    region.addHost(holder);
    positionHitRouter.register(
        UiPositionHitRouterV1.LayerV1.BASE, region.id, position, actionId, true);
    return button;
  }

  void setTicketMarginLeverageFromSlider(int halfUnits, boolean commit) {
    MarginLeverageV1 next =
        MarginLeverageV1.ofHalfUnits(
            TradingTerminalSessionPresenterV1.clampTicketMarginLeverageHalfUnitsLocally(
                halfUnits, session().tradingSettings.maximumMarginLeverageHalfUnits()));
    session().ticketMarginLeverage = next;
    if (session().tradingSettings.marginLongEnabled()
        && session().ticketSide == TradingTerminalSessionStateV1.TicketSide.BUY
        && session().ticketMode != TradingTerminalSessionStateV1.TicketMode.STOP
        && session().ticketFinancing != TradingTerminalSessionStateV1.TicketFinancing.SHORT_CLOSE) {
      session().ticketFinancing = TradingTerminalSessionStateV1.TicketFinancing.MARGIN_LONG;
    }
    if (activeTradingTicketView != null
        && activeTradingTicketView.form().hasAction("ticket-financing")) {
      activeTradingTicketView
          .form()
          .action("ticket-financing")
          .setLabel(
              session().label("sxb.ui.ticket.financing.margin", "MARGIN")
                  + " "
                  + TradingTerminalSessionController.marginLeverageText(next));
    }
    session()
        .logUiDetailed(
            "marginLeverageSelected halfUnits="
                + next.halfUnits()
                + " financing="
                + session().ticketFinancing.name()
                + " commit="
                + commit);
    if (commit) {
      renderLocal();
    }
  }

  float buttonWidthForText(String text, float minimumWidth) {
    WorkstationRegion region = activeWorkstationRegion;
    if (region == null) {
      return Math.max(24f, minimumWidth);
    }
    TooltipMakerAPI measure = region.panel.createUIElement(1f, 1f, false);
    measure.setParaFontDefault();
    return Math.max(minimumWidth, Math.min(480f, measure.computeStringWidth(text) + 12f));
  }

  float addRightAlignedChartControl(
      float right,
      float chartY,
      float minimumWidth,
      String text,
      Object actionId,
      Color textColor,
      boolean enabled) {
    float width = buttonWidthForText(text, minimumWidth);
    float left = right - width;
    addWorkstationButtonAt(
        left,
        chartY + 4f,
        width,
        22f,
        text,
        actionId,
        textColor,
        textColor.equals(WORKSTATION_ACCENT)
            ? new Color(
                UiTheme.defaults()
                    .colors()
                    .ensureContrast(
                        UiTheme.defaults().colors().background(), textColor.getRGB(), 4.5d),
                true)
            : WORKSTATION_PANEL_ALT,
        enabled);
    return left - 3f;
  }

  /** 创建标的详情的稳定单行结构，后续只更新标签文字。 */
  void buildStableQuotePanel(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot, float width) {
    ui.setParaFontDefault();
    LabelAPI title = addFittedPara(ui, " ", WORKSTATION_ACCENT, 1f);
    LabelAPI quote = addFittedPara(ui, " ", WORKSTATION_INFO, 0f);
    quotePanelState = new QuotePanelState(ui, title, null, null, quote, null, null, null);
    updateStableQuotePanel(ui, snapshot, width);
  }

  /** 原地更新标的详情；所有行按 Tooltip 的真实字体宽度截断，避免自动换行叠字。 */
  void updateStableQuotePanel(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot, float width) {
    QuotePanelState state = quotePanelState;
    if (state == null) {
      return;
    }
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(snapshot);
    if (!selected.isPresent()) {
      setStableQuoteText(ui, state.title, "-", width);
      setStableQuoteText(
          ui,
          state.quote,
          session().label("sxb.ui.order.no_market", "No committed market."),
          width);
      return;
    }
    FillStagedCommitMarketStateV1 market = selected.get();
    String instrumentId = market.snapshot().instrumentId();
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(snapshot);
    long delta = presenter.hasSelectedCleanMarkDelta ? presenter.selectedCleanMarkDeltaRaw : 0L;
    String changeText = "-";
    if (presenter.hasSelectedPreviousCleanMark
        && presenter.hasSelectedCleanMarkDelta
        && presenter.hasSelectedCleanMarkChangePpm) {
      changeText =
          (delta > 0L ? "+" : "")
              + TradingTerminalSessionController.priceDeltaText(delta)
              + "  "
              + session().signedPercent(presenter.selectedCleanMarkChangePpm);
    }
    String companyName = session().instrumentDisplayName(instrumentId);
    int companyNameColor = session().companyNameColor(instrumentId);
    setStableQuoteText(
        ui,
        state.title,
        TradingTerminalSessionController.priceText(market.snapshot().cleanMark()),
        width);
    setStableQuoteText(
        ui,
        state.name,
        session().instrumentBusinessTitle(instrumentId),
        width,
        companyName,
        companyNameColor);
    setStableQuoteText(
        ui,
        state.change,
        session().label("sxb.ui.runtime.change", "CHANGE") + "  " + changeText,
        width);
    setStableQuoteText(
        ui,
        state.quote,
        session().label("sxb.ui.runtime.bid", "BID")
            + " "
            + TradingTerminalSessionController.priceText(market.snapshot().bid())
            + "  "
            + session().label("sxb.ui.runtime.ask", "ASK")
            + " "
            + TradingTerminalSessionController.priceText(market.snapshot().ask())
            + "  "
            + session().label("sxb.ui.runtime.spread", "SPREAD")
            + " "
            + (presenter.hasSelectedSpreadRaw
                ? TradingTerminalSessionController.priceDeltaText(presenter.selectedSpreadRaw)
                : "-")
            + "  "
            + session().label("sxb.ui.orders.fill_tick", "TICK")
            + " "
            + market.snapshot().tick()
            + "  "
            + session().instrumentStatusWithReason(market),
        width);
    String range = "-";
    long high = Long.MIN_VALUE;
    long low = Long.MAX_VALUE;
    for (CommittedPriceSampleV1 sample : session().readPriceHistoryDirect(instrumentId)) {
      if (sample.dayId() != market.snapshot().dayId()) {
        continue;
      }
      high = Math.max(high, sample.price().raw());
      low = Math.min(low, sample.price().raw());
    }
    if (high != Long.MIN_VALUE) {
      range =
          TradingTerminalSessionController.priceText(Price.ofRaw(low))
              + " - "
              + TradingTerminalSessionController.priceText(Price.ofRaw(high));
    }
    setStableQuoteText(
        ui,
        state.session,
        session().label("sxb.ui.workstation.session_range", "SESSION RANGE")
            + " "
            + range
            + "  "
            + session().label("sxb.ui.runtime.cash_balance", "Cash balance")
            + " "
            + session().money(snapshot.account().cashFree().minorUnits()),
        width);
    PositionAggregateV1 position = presenter.positionAggregatesById.get(instrumentId);
    long units = position == null ? 0L : position.overflow ? -1L : position.signedUnits;
    if (units > 0L) {
      setStableQuoteText(
          ui,
          state.position,
          session().label("sxb.ui.runtime.positions", "POSITION")
              + " "
              + units
              + "  "
              + session().label("sxb.ui.workstation.average_cost", "AVG COST")
              + " "
              + position.averageCostText,
          width);
    } else {
      setStableQuoteText(
          ui,
          state.position,
          session().label("sxb.ui.runtime.positions", "POSITION") + " 0",
          width);
    }
    String riskText = "";
    if (snapshot.riskResult().isPresent() && snapshot.riskResult().get().snapshot().isPresent()) {
      StockRiskSnapshotV1 riskSnapshot = snapshot.riskResult().get().snapshot().get();
      String ratio = session().marginRatioText(presenter);
      riskText =
          session().label("sxb.ui.runtime.risk", "RISK")
              + " "
              + session().riskStatusText(riskSnapshot.status())
              + "  "
              + session().label("sxb.ui.runtime.margin_ratio", "MARGIN")
              + " "
              + ratio;
    }
    setStableQuoteText(ui, state.risk, riskText, width);
    String compactTitle =
        TradingTerminalSessionController.priceText(market.snapshot().cleanMark())
            + "   "
            + session().instrumentBusinessTitle(instrumentId)
            + "   "
            + changeText;
    StringBuilder compactDetail =
        new StringBuilder(session().label("sxb.ui.runtime.bid", "BID"))
            .append(' ')
            .append(TradingTerminalSessionController.priceText(market.snapshot().bid()))
            .append("   ")
            .append(session().label("sxb.ui.runtime.ask", "ASK"))
            .append(' ')
            .append(TradingTerminalSessionController.priceText(market.snapshot().ask()));
    if (!"-".equals(range)) {
      compactDetail
          .append("   ")
          .append(session().label("sxb.ui.workstation.session_range", "SESSION RANGE"))
          .append(' ')
          .append(range);
    }
    compactDetail
        .append("   ")
        .append(session().label("sxb.ui.runtime.positions", "POSITION"))
        .append(' ')
        .append(units < 0L ? "-" : Long.toString(units));
    if (!riskText.isEmpty()) {
      compactDetail.append("   ").append(riskText);
    }
    setStableQuoteText(ui, state.title, compactTitle, width, companyName, companyNameColor);
    setStableQuoteText(ui, state.quote, compactDetail.toString(), width);
  }

  static void setStableQuoteText(TooltipMakerAPI ui, LabelAPI label, String text, float width) {
    if (label == null) {
      return;
    }
    String fitted = fitWorkstationTextLines(ui, text == null ? "" : text, Math.max(1f, width - 4f));
    if (!fitted.equals(label.getText())) {
      label.setText(fitted);
      // Text 更新后必须重新测量；否则部分字体实现会保留上一帧的旧字形布局并叠在新文本后面。
      label.autoSizeToWidth(Math.max(1f, width - 4f));
    }
  }

  static void setStableQuoteText(
      TooltipMakerAPI ui,
      LabelAPI label,
      String text,
      float width,
      String companyName,
      int companyNameColor) {
    setStableQuoteText(ui, label, text, width);
    if (label != null) {
      applyCompanyNameHighlight(
          label, label.getText(), text == null ? "" : text, companyName, companyNameColor);
    }
  }

  static Color riskStateColor(CommittedSnapshotV1 snapshot) {
    if (!snapshot.riskResult().isPresent() || !snapshot.riskResult().get().snapshot().isPresent()) {
      return WORKSTATION_ACCENT;
    }
    return riskColor(snapshot.riskResult().get().snapshot().get().status());
  }

  TooltipMakerAPI addWorkstationElement(
      float x, float y, float width, float height, boolean scrollable, boolean alternate) {
    WorkstationRegion region = activeWorkstationRegion;
    if (region == null) {
      throw new IllegalStateException("workstation element requires an active region");
    }
    TooltipMakerAPI element =
        region.panel.createUIElement(
            Math.max(40f, scaled(width)), Math.max(24f, scaled(height)), scrollable);
    // 直接 addButton 的宿主同样必须接收输入；统一设置可避免订单页、票据或摘要行漏配。
    element.setForceProcessInput(true);
    element.setActionListenerDelegate((data, source) -> buttonPressed(data));
    element.setParaFontColor(WORKSTATION_TEXT);
    element.setBgAlpha(alternate ? 0.12f : 0f);
    region.panel.addUIElement(element).inTL(scaled(x - region.x), scaled(y - region.y));
    region.addHost(element);
    return element;
  }

  List<LabelAPI> buildChartAxisLabels(
      float x,
      float y,
      float width,
      float height,
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles,
      PriceChartVerticalBudgetV1 verticalBudget) {
    List<PriceChartAxisModelV1.AxisTickV1> ticks = session().visibleChartAxisTicks(visibleCandles);
    if (ticks.isEmpty()) {
      return Collections.emptyList();
    }
    float labelWidth = 92f;
    float plotLeft = x + 12f;
    float plotWidth = Math.max(labelWidth, width - 112f);
    float labelY = y + height - verticalBudget.bottomInset() + 6f;
    List<LabelAPI> labels = new ArrayList<LabelAPI>(ticks.size());
    for (int index = 0; index < ticks.size(); index++) {
      float progress = ticks.size() == 1 ? 0f : index / (float) (ticks.size() - 1);
      float tickCenter = plotLeft + plotWidth * progress;
      float labelX =
          Math.max(
              plotLeft,
              Math.min(plotLeft + plotWidth - labelWidth, tickCenter - labelWidth * 0.5f));
      labels.add(
          addWorkstationTextAt(
              labelX,
              labelY,
              labelWidth,
              14f,
              TradingTerminalSessionController.chartAxisText(ticks.get(index)),
              WORKSTATION_MUTED,
              false));
    }
    return labels;
  }

  String chartHelpText() {
    return session().chartPeriodText()
        + "  |  "
        + session().label("sxb.ui.chart.help", "Ctrl+wheel XY · Shift+wheel X · wheel Y · drag");
  }

  void renderCompanyResearch(
      TextPanelAPI text, CommittedSnapshotV1 runtimeState, TradingRuntimeSessionV1 runtime) {
    Optional<CompanyCatalogEntryV1> catalogCompany = session().selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      CompanyCatalogEntryV1 entry = catalogCompany.get();
      String companyName =
          session().catalogCompanyDisplayName(entry, session().localization.requestedLocale());
      text.addPara(companyName, new Color(session().catalogCompanyNameColor(entry), true));
      text.addPara(
          session()
              .productLabel(
                  "sxb.ui.company.catalog_unavailable",
                  "Catalog candidate only. No listed instrument, market, equity or news evidence "
                      + "exists in the current save.",
                  "仅为目录候选；当前存档没有对应的上市标的、市场、股本或资讯证据。"),
          legacyMutedTextColor());
      return;
    }
    Optional<FillStagedCommitMarketStateV1> market = session().selectedMarket(runtimeState);
    if (market.isPresent()) {
      String instrumentId = market.get().snapshot().instrumentId();
      String companyName = session().instrumentDisplayName(instrumentId);
      String subjectText =
          session().label("sxb.ui.company.subject", "Research subject") + ": " + companyName;
      LabelAPI subject = text.addPara(subjectText, legacyInfoTextColor());
      applyCompanyNameHighlight(
          subject,
          subject.getText(),
          subjectText,
          companyName,
          session().companyNameColor(instrumentId));
      renderCompanyLifecycle(text, runtimeState, market.get());
    }
    if (!session().snapshot.isPresent()) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.company.economy_unavailable",
                  "Campaign company evidence is unavailable."),
          legacyWarningTextColor());
      return;
    }
    GameEconomySnapshot economy = session().snapshot.get();
    text.addPara(
        session().label("sxb.ui.company.classified_industries", "Classified industries")
            + ": "
            + economy.classification().classifiedCount()
            + " | "
            + session().label("sxb.ui.company.unclassified_industries", "Unclassified")
            + ": "
            + economy.classification().unclassifiedCount()
            + " | "
            + session().label("sxb.ui.company.classification_conflicts", "Conflicts")
            + ": "
            + economy.classification().conflictCount());
    if (!economy.industryIds().isEmpty()) {
      text.addPara(
          session().label("sxb.ui.company.detected_industries", "Detected industries")
              + ": "
              + joinLimited(
                  economy.industryIds(), session().displaySettings.visibleIndustryLimit()));
    }
  }

  void renderCompanyLifecycle(
      TextPanelAPI text, CommittedSnapshotV1 runtimeState, FillStagedCommitMarketStateV1 market) {
    String instrumentId = market.snapshot().instrumentId();
    Optional<CompanyLifecycleTerminalStatusReadViewV1> lifecycleOptional =
        runtimeState.lifecycleTerminalStatus(instrumentId);
    if (!lifecycleOptional.isPresent()) {
      return;
    }
    CompanyLifecycleTerminalStatusReadViewV1 lifecycle = lifecycleOptional.get();
    OptionalLong positionUnits = lifecycle.positionUnits();
    if (!positionUnits.isPresent()) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.company.position_unavailable",
                  "Committed position quantity is unavailable."),
          legacyWarningTextColor());
      return;
    }
    boolean companyPresent = session().companyForInstrumentPresentation(instrumentId) != null;
    text.addPara(
        session().label("sxb.ui.company.lifecycle_status", "Lifecycle")
            + ": "
            + session().instrumentStatusText(lifecycle.instrumentStatus())
            + (companyPresent ? "" : " (market-only)")
            + " | "
            + session().label("sxb.ui.company.execution_status", "Execution")
            + ": "
            + session().availabilityText(lifecycle.availability())
            + " | "
            + session().label("sxb.ui.company.position_units", "Position")
            + ": "
            + positionUnits.getAsLong()
            + " | "
            + session().label("sxb.ui.company.active_orders", "Active orders")
            + ": "
            + lifecycle.activeOrderCount());
    if (lifecycle.blockedByActiveOrders()) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.company.settlement_blocked_orders",
                  "Cash settlement is blocked by active orders."),
          legacyWarningTextColor());
    } else if (lifecycle.cashSettlementReady()) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.company.settlement_ready",
                  "Position is ready for the cash-termination workflow."),
          legacyWarningTextColor());
    } else if (lifecycle.noResidualPosition()) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.company.settlement_no_position",
                  "No player position remains for termination settlement."),
          legacyMutedTextColor());
    } else if (lifecycle.settled()) {
      text.addPara(
          session()
              .label("sxb.ui.company.settlement_settled", "Instrument settlement is complete."),
          legacyPositiveTextColor());
    }
  }

  void renderMarketDirectory(TextPanelAPI text, CommittedSnapshotV1 runtimeState) {
    text.addPara(
        session().label("sxb.ui.runtime.markets", "Available markets"), legacyInfoTextColor());
    for (String instrumentId : new ArrayList<String>(runtimeState.markets().keySet())) {
      FillStagedCommitMarketStateV1 market = runtimeState.markets().get(instrumentId);
      String marker = instrumentId.equals(session().selectedInstrumentId) ? "> " : "  ";
      String companyName = session().instrumentDisplayName(instrumentId);
      String line =
          marker
              + companyName
              + " | "
              + session().label("sxb.ui.runtime.bid", "Bid")
              + ": "
              + session().money(market.snapshot().bid().raw())
              + " | "
              + session().label("sxb.ui.runtime.ask", "Ask")
              + ": "
              + session().money(market.snapshot().ask().raw())
              + " | "
              + session().instrumentStatusText(market.instrumentStatus())
              + " | "
              + session().availabilityText(market.availability());
      LabelAPI label = text.addPara(line);
      applyCompanyNameHighlight(
          label, label.getText(), line, companyName, session().companyNameColor(instrumentId));
    }
  }

  void renderPriceChange(
      TextPanelAPI text, CommittedSnapshotV1 snapshot, FillStagedCommitMarketStateV1 current) {
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(snapshot);
    if (!presenter.hasSelectedCleanMarkDelta) {
      return;
    }
    long delta = presenter.selectedCleanMarkDeltaRaw;
    String sign = delta > 0L ? "+" : "";
    text.addPara(
        session().label("sxb.ui.runtime.change", "Change") + ": " + sign + session().money(delta),
        legacyTextColor(directionColor(delta).getRGB()));
  }

  void renderRisk(TextPanelAPI text, CommittedSnapshotV1 snapshot) {
    Optional<RiskAccountProjectionReadViewV1> projectionOptional =
        session().riskAccountProjection(snapshot);
    if (!projectionOptional.isPresent()) {
      text.addPara(
          session().label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + session().label("sxb.ui.risk.unavailable", "Risk projection unavailable"),
          legacyWarningTextColor());
      return;
    }
    RiskAccountProjectionReadViewV1 projection = projectionOptional.get();
    if (!projection.riskSnapshot().isPresent()) {
      text.addPara(
          session().label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + session().riskUnavailableReasonText(projection.unavailableReason()),
          legacyWarningTextColor());
    } else {
      StockRiskSnapshotV1 risk = projection.riskSnapshot().get();
      text.addPara(
          session().label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + session().riskStatusText(risk.status())
              + " | "
              + session().label("sxb.ui.runtime.margin_ratio", "Margin ratio")
              + ": "
              + session().marginRatioText(session().sessionPresenterProjection(snapshot))
              + " | "
              + session().label("sxb.ui.risk.margin_equity", "Margin equity")
              + ": "
              + session().money(risk.marginEquity().minorUnits())
              + " | "
              + session().label("sxb.ui.runtime.available_margin", "Available margin")
              + ": "
              + session().money(risk.availableMargin().minorUnits()),
          riskColor(risk.status()));
      text.addPara(
          session().label("sxb.ui.risk.gross_exposure", "Gross exposure")
              + ": "
              + session().money(risk.grossExposure().minorUnits())
              + " | "
              + session().label("sxb.ui.risk.initial_margin", "Initial margin")
              + ": "
              + session().money(risk.initialMargin().minorUnits())
              + " | "
              + session().label("sxb.ui.risk.maintenance_margin", "Maintenance margin")
              + ": "
              + session().money(risk.maintenanceMargin().minorUnits()),
          legacyMutedTextColor());
    }
    if (projection.borrowDataUnavailable()) {
      text.addPara(
          session().label("sxb.ui.risk.borrow_unavailable", "Borrow data could not be read."),
          legacyWarningTextColor());
    } else if (session().selectedInstrumentId == null) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.risk.select_instrument",
                  "Select an instrument to inspect its borrow market."),
          legacyMutedTextColor());
    } else if (projection.borrowPools().isEmpty()) {
      text.addPara(
          session()
              .label("sxb.ui.risk.borrow_empty", "No borrow pool for the selected instrument."),
          legacyMutedTextColor());
    } else {
      text.addPara(
          session().label("sxb.ui.risk.borrow", "Borrow")
              + ": "
              + session().label("sxb.ui.risk.recalled", "Recalled")
              + " "
              + projection.recalledContractCount()
              + " | "
              + session().label("sxb.ui.risk.buy_in", "Buy-in")
              + " "
              + projection.buyInRequiredContractCount(),
          projection.buyInRequiredContractCount() > 0L
              ? legacyWarningTextColor()
              : legacyMutedTextColor());
      text.addPara(
          session().label("sxb.ui.risk.contracts", "Visible contracts")
              + ": "
              + projection.borrowContracts().size(),
          legacyMutedTextColor());
    }
    text.addPara(
        session().label("sxb.ui.risk.active_orders", "Active risk orders")
            + ": "
            + projection.activeRiskOrderCount(),
        legacyMutedTextColor());
  }

  void renderActiveOrders(
      TextPanelAPI text, CommittedSnapshotV1 snapshot, List<OrderReadViewV1> activeOrders) {
    if (activeOrders.isEmpty()) {
      return;
    }
    SessionPresenterProjectionV1 presenter = session().sessionPresenterProjection(snapshot);
    text.addPara(session().label("sxb.ui.orders.section", "Working orders"), legacyInfoTextColor());
    List<OrderReadViewV1> shown =
        TradingTerminalSessionController.limited(
            activeOrders, session().displaySettings.visibleOrderLimit());
    for (OrderReadViewV1 view : shown) {
      TradingRuntimeSessionV1.OrderFactV1 fact =
          presenter.orderFactsById.get(view.order().orderId());
      long filled = fact != null && fact.hasFilledUnits ? fact.filledUnits : -1L;
      String instrumentId = view.order().instrumentId();
      String companyName = session().instrumentDisplayName(instrumentId);
      StringBuilder line =
          new StringBuilder("  ")
              .append(session().sideText(view.order().side()))
              .append(" ")
              .append(session().orderTypeText(view.order().orderType()))
              .append("  ")
              .append(companyName)
              .append("  ")
              .append(session().label("sxb.ui.orders.filled", "已成交"))
              .append(" ")
              .append(filled)
              .append(" / ")
              .append(view.order().requestedQuantity().units());
      view.order()
          .limitPrice()
          .ifPresent(
              price ->
                  line.append(" | ")
                      .append(session().label("sxb.ui.orders.limit", "Limit"))
                      .append(" ")
                      .append(session().money(price.raw())));
      view.order()
          .triggerPrice()
          .ifPresent(
              price ->
                  line.append(" | ")
                      .append(session().label("sxb.ui.orders.trigger", "Trigger"))
                      .append(" ")
                      .append(session().money(price.raw())));
      line.append(" | ").append(session().orderStatusText(view.order().status()));
      LabelAPI label = text.addPara(line.toString());
      applyCompanyNameHighlight(
          label,
          label.getText(),
          line.toString(),
          companyName,
          session().companyNameColor(instrumentId));
    }
    if (activeOrders.size() > shown.size()) {
      text.addPara(
          session().label("sxb.ui.risk.more", "More") + " +" + (activeOrders.size() - shown.size()),
          legacyMutedTextColor());
    }
  }

  void renderRecentFills(TextPanelAPI text, List<CashTradingAccountReadViewV1.FillV1> fills) {
    if (fills.isEmpty()) {
      return;
    }
    text.addPara(session().label("sxb.ui.orders.fills", "Recent fills"), legacyInfoTextColor());
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      String companyName = session().instrumentDisplayName(fill.instrumentId());
      String line =
          "  "
              + session().sideText(fill.side())
              + " "
              + companyName
              + " "
              + fill.quantity().units()
              + " @ "
              + session().money(fill.fillPrice().raw())
              + " | "
              + session().label("sxb.ui.orders.fee", "Fee")
              + " "
              + session().optionalMoney(fill.feeMinorUnits())
              + " | "
              + session().label("sxb.ui.orders.realized_pnl", "Realized P&L")
              + " "
              + session().optionalSignedMoney(fill.realizedPnlMinorUnits())
              + " | "
              + session().label("sxb.ui.orders.fill_tick", "Tick")
              + " "
              + fill.transactionTick();
      LabelAPI label = text.addPara(line);
      applyCompanyNameHighlight(
          label,
          label.getText(),
          line,
          companyName,
          session().companyNameColor(fill.instrumentId()));
    }
  }

  void renderFeedback(TextPanelAPI text) {
    if (session().feedback == null || session().feedback.isEmpty()) {
      return;
    }
    text.addPara(
        session().feedback,
        session().feedbackError ? legacyWarningTextColor() : legacyPositiveTextColor());
  }

  void renderPersistenceStatus(TextPanelAPI text) {
    PersistenceStatusSummaryV1 status = session().safePersistenceStatus();
    StringBuilder line = new StringBuilder();
    line.append(session().label("sxb.ui.status.save_state", "Save state"))
        .append(": ")
        .append(
            status.writeAllowed()
                ? session().label("sxb.ui.status.writable", "Writable")
                : session().label("sxb.ui.status.read_only", "Read-only"))
        .append(" | ")
        .append(session().label("sxb.ui.status.save_event", "Save event"))
        .append(": ")
        .append(session().persistenceSaveEventText(status.saveEvent()));
    boolean warning =
        !status.writePipelineEnabled() || status.saveEvent() == PersistenceSaveEventV1.SAVE_FAILED;
    text.addPara(line.toString(), warning ? legacyWarningTextColor() : legacyMutedTextColor());
  }

  void renderSnapshot(TextPanelAPI text, GameEconomySnapshot value) {
    if (!session().displaySettings.showEconomyPreview()) {
      return;
    }
    text.addPara(
        session().label("sxb.ui.company.economy_overview", "Economy overview")
            + " ("
            + value.markets().size()
            + "):");
    if (value.markets().isEmpty()) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.readonly.note.no_markets", "No visible economic markets are available."));
    } else {
      for (GameMarketObservation market : value.markets()) {
        text.addPara(formatMarket(market));
      }
    }
  }

  String formatMarket(GameMarketObservation market) {
    String industries =
        market.industryNames().isEmpty()
            ? session()
                .label("sxb.ui.readonly.label.no_visible_industries", "No visible industries")
            : joinLimited(
                market.industryNames(), session().displaySettings.industryNamesPerMarketLimit());
    return "  "
        + market.name()
        + " ["
        + market.factionName()
        + "]  "
        + session().label("sxb.ui.readonly.label.size", "Size")
        + " "
        + market.size()
        + "  "
        + industries
        + "  "
        + session().label("sxb.ui.readonly.label.commodities", "Commodities")
        + " "
        + market.economicCommodityCount();
  }

  static String joinLimited(List<String> values, int maximum) {
    List<String> shown = TradingTerminalSessionController.limited(values, maximum);
    String joined = String.join(", ", shown);
    if (values.size() > maximum) {
      joined += ", ...";
    }
    return joined;
  }

  abstract void handleUiRenderFailure(String operation, Throwable failure);

  abstract UiRect activeWorkstationPorthole();

  abstract int activeWorkstationPortholeCount();

  abstract UiRect activeWorkstationPorthole(int index);

  abstract UiRect activeWorkstationInspectorPorthole();

  abstract UiRect activeWorkstationRailPorthole();

  abstract void drawRoundedLocalRect(
      Color color,
      float localX,
      float localY,
      float width,
      float height,
      float radius,
      float alpha);

  abstract void drawRoundedLocalWithHole(
      Color color,
      float localX,
      float localY,
      float width,
      float height,
      float radius,
      float alpha,
      UiRect hole);

  abstract void drawWorkstationChassis(
      float alpha, UiRect[] chartHoles, int chartHoleCount, UiRect inspectorHole, UiRect railHole);

  abstract void drawHeaderSegments(float alpha);

  abstract void drawWorkstationPortholeFrame(UiRect hole, float alpha, long animationTimeNanos);

  abstract void drawRoundedBounds(
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      long animationTimeNanos);

  abstract void drawWorkstationPanelOutline(TradingWorkstationLayoutV1.Bounds bounds, float alpha);

  abstract void drawRoundedSolidBounds(
      Color color,
      TradingWorkstationLayoutV1.Bounds bounds,
      float alpha,
      float radius,
      long animationTimeNanos);

  abstract void drawWorkstationHoverAccents(float alphaMult);

  abstract void drawWorkstationChart(float alphaMult);

  abstract Optional<CommittedSnapshotV1> renderRuntimeSession(TextPanelAPI text);

  abstract void configureWorkstationEscapeOption();

  abstract void rebuildWorkstation();

  abstract void configureOptions(Optional<CommittedSnapshotV1> current);
}
