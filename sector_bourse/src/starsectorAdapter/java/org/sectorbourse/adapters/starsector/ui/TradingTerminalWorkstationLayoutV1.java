/*
 * 职责：构建并局部刷新稳定 retained UiRoot、区域树、浮层和命中目标，维持唯一滚动与焦点 owner。
 * 边界：布局只消费 presenter Content 和 session 投影，不直接执行 OpenGL 或业务计算。
 * 线程/生命周期：只在战役主线程访问；retained 树与 GL 资源随当前对话框关闭释放。
 * 最近修改：2026-12-24。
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
import java.math.BigDecimal;
import java.math.RoundingMode;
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
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.observation.GameRuntimeIdentity;
import org.sectorbourse.adapters.starsector.trading.OrderTicketQuantityProjectionV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorMarketReturnPresentationProjectionV1.ViewV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.AssetFilter;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ChartMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.MarketSort;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.PositionAggregate;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.TicketFinancing;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.TicketMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.TicketSide;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.GlyphButton;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.NumericInputModalV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataViewV1;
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
import org.sectorbourse.adapters.starsector.ui.render.StarsectorUiRenderContext;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyLifecycleTerminalStatusReadViewV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.MarketWatchColumnLayoutV1;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartVerticalBudgetV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingListWindowV1;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
import org.sectorbourse.ui.TradingWorkstationSurfaceV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.ui.WorkstationButtonRowLayoutV1;
import org.sectorbourse.ui.WorkstationTextBudgetV1;

abstract class TradingTerminalWorkstationLayoutV1 extends TradingTerminalWorkstationPresenterV1 {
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
    float alpha = TradingTerminalWorkstationPaintV1.clamp01(alphaMult) * entryMainAlpha();
    long animationTimeNanos = System.nanoTime();
    // 外框、面板间隙与舷窗共享同一层极薄冷色玻璃；不绘制不透明底板，让 Campaign 地图持续可见。
    float windowWidth = workstationPosition.getWidth();
    float windowHeight = workstationPosition.getHeight();
    UiRect chartPorthole = activeWorkstationPorthole();
    UiRect inspectorPorthole = activeWorkstationInspectorPorthole();
    UiRect railPorthole = activeWorkstationRailPorthole();
    float glassTintAlpha =
        TradingTerminalWorkstationPaintV1.clamp01(
            alpha * TradingWorkstationPortholeV1.glassTintAlpha(animationTimeNanos));
    float glassWhiteAlpha =
        TradingTerminalWorkstationPaintV1.clamp01(
            alpha
                * (TradingWorkstationPortholeV1.glassWhiteAlpha(animationTimeNanos)
                    + TradingWorkstationPortholeV1.glassSheenAlpha(animationTimeNanos)));
    drawRoundedLocalRect(
        WORKSTATION_GLASS_TINT,
        0f,
        0f,
        windowWidth,
        windowHeight,
        TradingWorkstationChromeV1.OUTER_RADIUS,
        glassTintAlpha);
    drawRoundedLocalRect(
        Color.WHITE,
        0f,
        0f,
        windowWidth,
        windowHeight,
        TradingWorkstationChromeV1.OUTER_RADIUS,
        glassWhiteAlpha);
    drawRoundedLocalOutline(
        WORKSTATION_EDGE,
        0f,
        0f,
        windowWidth,
        windowHeight,
        TradingWorkstationChromeV1.OUTER_RADIUS,
        TradingTerminalWorkstationPaintV1.clamp01(alpha * 0.34f),
        1f);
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
            TradingWorkstationChromeV1.PANEL_RADIUS);
      }
      drawWorkstationPanelOutline(marketWatch, alpha);
    }
    TradingWorkstationLayoutV1.Bounds quote = workstationLayout.quote();
    drawRoundedBounds(
        WORKSTATION_PANEL_ALT,
        quote,
        TradingWorkstationSurfaceV1.INFO_STRIP * alpha,
        TradingWorkstationChromeV1.PANEL_RADIUS);
    drawWorkstationPanelOutline(quote, alpha);
    TradingWorkstationLayoutV1.Bounds chart = workstationLayout.chart();
    if (chartPorthole.isPositive()) {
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
    } else {
      drawRoundedBounds(
          WORKSTATION_CHART,
          chart,
          TradingWorkstationSurfaceV1.CHART * alpha,
          TradingWorkstationChromeV1.PANEL_RADIUS);
    }
    drawWorkstationPanelOutline(chart, alpha);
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
            TradingWorkstationChromeV1.PANEL_RADIUS);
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
    float frameAlpha = TradingTerminalWorkstationPaintV1.clamp01(alphaMult) * entryMainAlpha();
    drawWorkstationHoverAccents(frameAlpha);
    TradingTerminalWorkstationPaintV1.drawLine(
        x + navigationMarkerX,
        y + height - workstationLayout.navigation().bottom() + 1f,
        x + navigationMarkerX + navigationMarkerWidth,
        y + height - workstationLayout.navigation().bottom() + 1f,
        WORKSTATION_ACCENT,
        frameAlpha);
    if (session().numericInputTarget == null) {
      drawWorkstationChart(frameAlpha);
    }
    renderEntryTitleOverlay(alphaMult);
  }

  void renderEntryTitleOverlay(float alphaMult) {
    if (entryTitleUiRoot == null
        || entryTitleMotion == null
        || entryTitleMotion.titleAlpha() <= 0.001f
        || workstationPosition == null
        || workstationPosition.getWidth() <= 0f
        || workstationPosition.getHeight() <= 0f) {
      return;
    }
    float width = workstationPosition.getWidth();
    float height = workstationPosition.getHeight();
    UiRect viewport = UiRect.viewport(width, height);
    if (entryTitleViewport == null
        || Math.abs(entryTitleViewport.width() - width) > 0.5f
        || Math.abs(entryTitleViewport.height() - height) > 0.5f) {
      entryTitleUiRoot.layout(viewport);
      entryTitleViewport = viewport;
    }
    StarsectorUiRenderContext renderContext =
        new StarsectorUiRenderContext(
            workstationPosition,
            TradingTerminalWorkstationPaintV1.clamp01(alphaMult),
            UiTheme.defaults());
    renderContext.pushClip(viewport);
    try {
      entryTitleUiRoot.paint(renderContext);
    } finally {
      renderContext.popClip();
    }
  }

  /**
   * 行情详情是高频更新区，已经建立的标签树不能在每个 tick 重新挂载。
   *
   * <p>首次进入交易页仍由完整布局创建标签；后续只更新稳定的单行文本。切换工作区或布局失效时 才走区域重建，避免宿主保留旧 Tooltip 后形成肉眼可见的双层文字。
   */
  void refreshWorkstationQuoteRegion() {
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
    if (session().assetFilter == AssetFilter.FUTURES) {
      return updateCommodityMarketRows();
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

  /** 商品行只原地更新真实报价文本；集合变化时交回区域重建。 */
  boolean updateCommodityMarketRows() {
    if (!session().productQuoteView.isPresent()) {
      return false;
    }
    List<ProductQuoteUiProvider.ProductQuoteV1> quotes = session().productQuoteView.get().quotes();
    List<String> identities = new ArrayList<String>(quotes.size());
    for (ProductQuoteUiProvider.ProductQuoteV1 quote : quotes) {
      identities.add(quote.key().identity());
    }
    if (!sameStringKeys(identities, workstationMarketButtons)) {
      return false;
    }
    int changed = 0;
    for (ProductQuoteUiProvider.ProductQuoteV1 quote : quotes) {
      ButtonAPI button = workstationMarketButtons.get(quote.key().identity());
      if (button == null) {
        return false;
      }
      String text = session().commodityMarketRowText(quote);
      String identity = quote.key().identity();
      if (!text.equals(workstationMarketButtonTexts.get(identity))) {
        button.setText(text);
        workstationMarketButtonTexts.put(identity, text);
        changed++;
      }
      boolean selected =
          session().selectedCommodityKey != null
              && session().selectedCommodityKey.equals(quote.key());
      if (button.isChecked() != selected) {
        button.setChecked(selected);
      }
    }
    if (changed > 0) {
      session().logUiSummary("commodityRowsChanged=" + changed);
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
          Color.LIGHT_GRAY);
      text.addPara(
          session().label("sxb.ui.workspace.current", "Workspace")
              + ": "
              + session().workspaceLabel(session().navigation.current()),
          Color.CYAN);
      renderPersistenceStatus(text);
    }
    CommittedSnapshotV1 previousRuntime = session().runtimeSnapshot.orElse(null);
    // 先刷新已提交运行时事实，再重建选项，确保展示的代际、订单版本和市场 tick 与玩家可选择的命令一致。
    session().runtimeSnapshot = renderRuntimeSession(text);
    session().logRuntimeDataChange(previousRuntime, session().runtimeSnapshot.orElse(null));
    session().refreshCommodityBook(false);
    if (text != null
        && !session().displaySnapshot().isPresent()
        && session().isProductQuoteVisible()) {
      if (session().isCommodityWorkspaceActive()) {
        renderCommodityDirectoryText(text);
      }
      if (session().isCommodityDetailActive()) {
        renderCommodityQuoteText(text);
      }
    }
    if (text != null && session().navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
      renderDividendText(text);
    }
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
            Color.ORANGE);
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
    if (session().nativeWorkstation) {
      configureWorkstationEscapeOption();
      if (!session().workstationRebuildPending) {
        rebuildWorkstation();
      }
    } else {
      configureOptions(session().runtimeSnapshot);
    }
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
            rootWidth, rootHeight, new RetainedOverlayHostPlugin(root));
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
            rootWidth, rootHeight, new RetainedOverlayHostPlugin(root));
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
            rootWidth, rootHeight, new RetainedOverlayHostPlugin(root));
    workstationRoot.addComponent(modalHost).inTL(0f, 0f);
    workstationRoot.bringComponentToTop(modalHost);
    numericInputModalHost = modalHost;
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
        || workstationLayout == null) {
      return false;
    }
    return Math.abs(workstationLayout.header().width() - width) < 1f
        && Math.abs(workstationLayout.header().height() - height) < 1f;
  }

  boolean shouldShowInspector() {
    return session().workstationInspectorOpen;
  }

  /** 左栏在市场、交易和公司研究页承载当前工作区需要的上下文列表。 */
  static boolean shouldShowMarketWatch(WorkspaceId workspace) {
    return workspace == WorkspaceId.MARKETS
        || workspace == WorkspaceId.INSTRUMENT
        || workspace == WorkspaceId.COMPANY_RESEARCH;
  }

  void refreshWorkstationRegions() {
    session().workstationChartVisible = false;
    session().workstationChartInstrumentId = null;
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
    addWorkstationRegion(
        WorkstationRegionId.QUOTE, quote.x(), quote.y(), quote.width(), quote.height());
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
    CustomPanelAPI panel =
        workstationContent.createCustomPanel(
            Math.max(1f, width), Math.max(1f, height), new WorkstationRegionPlugin(id, null, 0f));
    workstationContent.addComponent(panel).inTL(x, y);
    workstationRegions.put(id, new WorkstationRegion(id, panel, x, y, width));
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
    workstationHeaderLayout =
        TradingWorkstationHeaderLayoutV1.resolve(bounds.width(), bounds.height());
    StarsectorBitmapFontV1.prepare("insignia15LTaa");
    if (workstationHeaderNavigation == null) {
      workstationHeaderNavigation = workstationHeaderNavigation();
    }
    workstationHeaderView =
        new TradingWorkstationHeaderViewV1(
            Math.max(1, Math.round(bounds.width())),
            Math.max(1, Math.round(bounds.height())),
            workstationHeaderContent(workstationHeaderNavigation));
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

  /** 行业轮播只替换一个 Label，不重建导航按钮或工作区。 */
  void updateSectorBreadthTicker(long nowNanos) {
    if (workstationNavigationView == null) {
      return;
    }
    CommittedSnapshotV1 current = session().displaySnapshot().orElse(null);
    if (current != sectorBreadthTickerSnapshot) {
      sectorBreadthTickerSnapshot = current;
      sectorBreadthTickerPages =
          current == null
              ? Collections.<String>emptyList()
              : session().sectorBreadthTickerPages(current);
      sectorBreadthTickerPage = 0;
      sectorBreadthTickerRotateNanos = nowNanos + 2_800_000_000L;
    } else if (sectorBreadthTickerPages.size() > 1 && nowNanos >= sectorBreadthTickerRotateNanos) {
      sectorBreadthTickerPage = (sectorBreadthTickerPage + 1) % sectorBreadthTickerPages.size();
      sectorBreadthTickerRotateNanos = nowNanos + 2_800_000_000L;
    }
    String next = sectorBreadthTickerText();
    if (!next.equals(workstationNavigationView.status())) {
      workstationNavigationView.setStatus(next);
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
        buttonWidthForText(periodLabel, 48f)
      };
      WorkstationButtonRowLayoutV1.LayoutV1 layout =
          WorkstationButtonRowLayoutV1.fit(
              x, availableWidth, controlGap, preferredWidths, new float[] {40f, 40f, 44f, 48f});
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
    if (session().assetFilter == AssetFilter.FUTURES) {
      buildCommodityMarketRows(markets, x, y, width, height);
      return;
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
    marketScreenerView = new MarketScreenerViewV1(viewWidth, viewHeight, content);
    marketScreenerUiRoot = attachDataChainHealth(new UiRoot(marketScreenerView));
    for (UiNode target : marketScreenerView.focusTargets()) {
      marketScreenerUiRoot.registerFocusTarget(target);
    }
    marketScreenerLayoutDirty = true;
  }

  void clearMarketScreenerView() {
    marketScreenerUiRoot = null;
    marketScreenerView = null;
    marketScreenerLayoutDirty = false;
    marketScreenerWidth = 0f;
  }

  void buildMarketInspectorView(float width, float height, CommittedSnapshotV1 current) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    ReadOnlyDataViewV1 view =
        new ReadOnlyDataViewV1(viewWidth, viewHeight, marketInspectorContent(current));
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

  /** 构建真实商品报价列表；商品页不显示成交量或伪可交易状态。 */
  void buildCommodityMarketRows(
      TooltipMakerAPI markets, float x, float y, float width, float height) {
    addWorkstationTextAt(
        x,
        y,
        Math.max(100f, width - 12f),
        18f,
        session().productLabel("sxb.ui.commodity.list.title", "COMMODITIES", "商品"),
        WORKSTATION_TEXT,
        true);
    addWorkstationTextAt(
        x,
        y + 22f,
        Math.max(100f, width - 12f),
        18f,
        String.format(
            Locale.ROOT,
            "%-14s %9s %8s %8s %8s %5s",
            session().productLabel("sxb.ui.commodity.column.name", "NAME", "名称"),
            session().productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK"),
            session().productLabel("sxb.ui.commodity.column.bid", "BID", "买价"),
            session().productLabel("sxb.ui.commodity.column.ask", "ASK", "卖价"),
            session().productLabel("sxb.ui.commodity.mid", "MID", "中间价"),
            session().productLabel("sxb.ui.commodity.column.markets", "MKTS", "市场")),
        WORKSTATION_MUTED,
        false);
    if (!session().productQuoteProvider.isPresent()) {
      addWorkstationTextAt(
          x,
          y + 44f,
          Math.max(100f, width - 12f),
          18f,
          session()
              .productLabel(
                  "sxb.ui.commodity.provider_unavailable",
                  "Commodity quote provider is unavailable.",
                  "商品报价接口不可用。"),
          WORKSTATION_MUTED,
          false);
      return;
    }
    if (!session().productQuoteView.isPresent()) {
      addWorkstationTextAt(
          x,
          y + 44f,
          Math.max(100f, width - 12f),
          18f,
          session().productQuoteReadError == null
              ? session()
                  .productLabel(
                      "sxb.ui.commodity.collecting",
                      "Collecting real commodity quotes. No synthetic rows are shown.",
                      "正在收集真实商品报价，不显示合成数据。")
              : session()
                  .productLabel(
                      "sxb.ui.commodity.unavailable",
                      "Commodity quotes are unavailable. Use Refresh to retry.",
                      "商品报价暂不可用，可使用刷新重试。"),
          WORKSTATION_MUTED,
          false);
      return;
    }
    List<ProductQuoteUiProvider.ProductQuoteV1> quotes = session().productQuoteView.get().quotes();
    if (quotes.isEmpty()) {
      addWorkstationTextAt(
          x,
          y + 44f,
          Math.max(100f, width - 12f),
          18f,
          session()
              .productLabel(
                  "sxb.ui.commodity.empty",
                  "No committed commodity quotes are available.",
                  "当前没有已提交商品报价。"),
          WORKSTATION_MUTED,
          false);
      return;
    }
    for (int rowIndex = 0; rowIndex < quotes.size(); rowIndex++) {
      ProductQuoteUiProvider.ProductQuoteV1 quote = quotes.get(rowIndex);
      ProductQuoteUiProvider.ProductQuoteKeyV1 key = quote.key();
      String identity = key.identity();
      String row = session().commodityMarketRowText(quote);
      ButtonAPI button =
          addWorkstationButtonAt(
              x,
              y + 44f + rowIndex * 22f,
              WorkstationTextBudgetV1.availableWidth(width, 12f),
              21f,
              row,
              TradingTerminalSessionController.OPTION_SELECT_COMMODITY_PREFIX + key.optionToken(),
              session().selectedCommodityKey != null && session().selectedCommodityKey.equals(key)
                  ? WORKSTATION_ACCENT
                  : WORKSTATION_TEXT,
              session().selectedCommodityKey != null && session().selectedCommodityKey.equals(key)
                  ? WORKSTATION_PANEL_ALT
                  : WORKSTATION_PANEL,
              true);
      button.setChecked(
          session().selectedCommodityKey != null && session().selectedCommodityKey.equals(key));
      button.setQuickMode(true);
      workstationMarketButtons.put(identity, button);
      workstationMarketButtonTexts.put(identity, row);
    }
  }

  /** 按当前页面选择共享 retained 上下文条；商品详情保持独立渲染路径。 */
  void buildWorkstationQuoteRegion(float x, float y, float width, float height) {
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
    if (isSecondaryWorkspace(session().navigation.current())) {
      return true;
    }
    return !session().isCommodityDetailActive() && !session().isCommodityWorkspaceActive();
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
    if (session().isCommodityDetailActive()
        && session().navigation.current() != WorkspaceId.MARKETS) {
      renderWorkstationCommodityQuote(center, width);
      return;
    }
    if (session().isCommodityWorkspaceActive()) {
      renderWorkstationCommoditySummary(center, width);
      return;
    }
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
        || workspace == WorkspaceId.DIAGNOSTICS) {
      float visibleWidth = companyResearchTabsVisibleWidth(x, width);
      CommittedSnapshotV1 current = session().displaySnapshot().orElse(null);
      ReadOnlyDataContentV1 content;
      if (current == null) {
        content =
            readOnlyUnavailableContent(
                session()
                    .label(
                        "sxb.ui.runtime.unavailable",
                        "The trading service is temporarily unavailable."));
      } else if (workspace == WorkspaceId.ORDERS) {
        content = ordersPageContent(current);
      } else if (workspace == WorkspaceId.ACCOUNT) {
        content = accountPageContent(current, Math.max(1, Math.round(height)));
      } else {
        content = diagnosticsMainContent(current);
      }
      buildReadOnlyDataView(visibleWidth, height, content);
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
    int buys = 0;
    int sells = 0;
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      if (view.order().side() == OrderSide.BUY) {
        buys++;
      } else {
        sells++;
      }
    }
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
        session().label("sxb.ui.nav.account", "PORTFOLIO & RISK").toUpperCase(Locale.ROOT)
            + "  |  "
            + session().label("sxb.ui.account.net_assets", "NET ASSETS")
            + "  "
            + netAssetsText,
        WORKSTATION_ACCENT,
        0f);
    addFittedPara(
        ui,
        session().label("sxb.ui.runtime.cash_balance", "Cash balance")
            + " "
            + session().money(account.cashFree().minorUnits())
            + "   "
            + session().label("sxb.ui.runtime.reserved", "RESERVED")
            + " "
            + session().money(account.orderReserved().minorUnits())
            + "   "
            + session().label("sxb.ui.runtime.position_value", "POSITION VALUE")
            + " "
            + session().money(snapshot.positionValueMinorUnits())
            + "   "
            + session().label("sxb.ui.runtime.available_to_withdraw", "WITHDRAWABLE")
            + " "
            + session().money(snapshot.availableToWithdrawMinorUnits())
            + "   "
            + session().label("sxb.ui.account.positions", "POSITIONS")
            + " "
            + snapshot.positionLots().size()
            + "   "
            + session().label("sxb.ui.orders.section", "WORKING ORDERS")
            + " "
            + snapshot.activeOrders().size()
            + "   "
            + session().label("sxb.ui.risk.dashboard", "RISK")
            + " "
            + session().riskStateText(snapshot),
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
    addFittedPara(
        ui,
        session()
                .label("sxb.ui.context.company_research", "COMPANY RESEARCH")
                .toUpperCase(Locale.ROOT)
            + "  |  "
            + session().instrumentDisplayName(instrumentId),
        WORKSTATION_ACCENT,
        0f);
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
    addFittedPara(
        ui,
        session()
                .label("sxb.ui.context.company_research", "COMPANY RESEARCH")
                .toUpperCase(Locale.ROOT)
            + "  |  "
            + session().catalogCompanyDisplayName(entry, session().localization.requestedLocale()),
        WORKSTATION_ACCENT,
        0f);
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

  void buildReadOnlyDataView(float width, float height, ReadOnlyDataContentV1 content) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    readOnlyDataWidth = viewWidth;
    readOnlyDataView = new ReadOnlyDataViewV1(viewWidth, viewHeight, content, true);
    readOnlyDataUiRoot = attachDataChainHealth(new UiRoot(readOnlyDataView));
    for (UiNode target : readOnlyDataView.focusTargets()) {
      readOnlyDataUiRoot.registerFocusTarget(target);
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
    session().workstationRebuildPending = session().nativeWorkstation;
  }

  void renderOrdersSidePanel(float width, float height, CommittedSnapshotV1 snapshot) {
    buildTradingPanelView(width, height, ordersSidePanelContent(snapshot), 8, 5);
  }

  /** 公司侧栏始终说明公司行动能力状态，不能因分红 runtime 缺失留下整块空面板。 */
  void renderCompanySidePanel(
      float x, float y, float width, float height, CommittedSnapshotV1 snapshot) {
    buildTradingPanelView(width, height, companySidePanelContent(snapshot), 8, 5);
  }

  void renderDiagnosticsSidePanel(
      float x, float y, float width, float height, CommittedSnapshotV1 snapshot) {
    buildTradingPanelView(width, height, diagnosticsSidePanelContent(), 8, 5);
  }

  void renderWorkstationCommoditySummary(TooltipMakerAPI ui, float width) {
    ui.setParaSmallOrbitron();
    addFittedPara(
        ui,
        session().productLabel("sxb.ui.commodity.screener", "COMMODITY SCREENER", "商品行情"),
        WORKSTATION_MUTED,
        0f);
    ui.setParaFontDefault();
    if (!session().productQuoteView.isPresent()) {
      addFittedPara(
          ui,
          session().productQuoteReadError == null
              ? session()
                  .productLabel(
                      "sxb.ui.commodity.collecting",
                      "Collecting real commodity quotes. No synthetic rows are shown.",
                      "正在收集真实商品报价，不显示合成数据。")
              : session().productQuoteReadError,
          WORKSTATION_MUTED,
          6f);
      return;
    }
    addFittedPara(
        ui,
        session().productQuoteView.get().quotes().size()
            + " "
            + session().productLabel("sxb.ui.commodity.listed", "commodity quotes", "商品报价"),
        WORKSTATION_INFO,
        3f);
    addFittedPara(
        ui,
        String.format(
            Locale.ROOT,
            "%-14s %9s %8s %8s %8s %5s",
            session().productLabel("sxb.ui.commodity.column.name", "NAME", "名称"),
            session().productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK"),
            session().productLabel("sxb.ui.commodity.column.bid", "BID", "买价"),
            session().productLabel("sxb.ui.commodity.column.ask", "ASK", "卖价"),
            session().productLabel("sxb.ui.commodity.mid", "MID", "中间价"),
            session().productLabel("sxb.ui.commodity.column.markets", "MKTS", "市场")),
        WORKSTATION_MUTED,
        5f);
    int count = 0;
    for (ProductQuoteUiProvider.ProductQuoteV1 quote : session().productQuoteView.get().quotes()) {
      ButtonAPI button =
          ui.addButton(
              session().commodityMarketRowText(quote),
              TradingTerminalSessionController.OPTION_SELECT_COMMODITY_PREFIX
                  + quote.key().optionToken(),
              session().selectedCommodityKey != null
                      && session().selectedCommodityKey.equals(quote.key())
                  ? WORKSTATION_ACCENT
                  : WORKSTATION_TEXT,
              session().selectedCommodityKey != null
                      && session().selectedCommodityKey.equals(quote.key())
                  ? WORKSTATION_PANEL_ALT
                  : WORKSTATION_PANEL,
              Alignment.LMID,
              CutStyle.NONE,
              WorkstationTextBudgetV1.availableWidth(width, 28f),
              22f,
              0f);
      button.setQuickMode(true);
      count++;
    }
    if (count == 0) {
      addFittedPara(
          ui,
          session()
              .productLabel(
                  "sxb.ui.commodity.empty",
                  "No committed commodity quotes are available.",
                  "当前没有已提交商品报价。"),
          WORKSTATION_MUTED,
          6f);
    }
  }

  void renderWorkstationCommodityQuote(TooltipMakerAPI ui, float width) {
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = session().selectedCommodityQuote();
    if (!selected.isPresent()) {
      addFittedPara(
          ui,
          session()
              .productLabel(
                  "sxb.ui.commodity.read_unavailable",
                  "The selected commodity quote is not available in the latest refresh.",
                  "最新刷新中缺少所选商品报价。"),
          WORKSTATION_ACCENT,
          8f);
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 quote = selected.get();
    ui.setParaOrbitronLarge();
    addFittedPara(
        ui,
        session().commodityDisplayName(quote.key())
            + "   "
            + TradingTerminalSessionController.priceText(Price.ofRaw(quote.midRaw())),
        WORKSTATION_ACCENT,
        1f);
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        session()
            .productLabel(
                "sxb.ui.commodity.cash_settlement_note",
                "This is a cash-settled contract. No physical commodity is delivered.",
                "这是现金结算合约，不交付实物商品。"),
        WORKSTATION_INFO,
        4f);
    addFittedPara(
        ui,
        session().productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
            + "  "
            + TradingTerminalSessionController.commodityTickText(quote.gameDay(), quote.tick())
            + "     "
            + session().productLabel("sxb.ui.runtime.bid", "BID", "买价")
            + "  "
            + session().optionalPriceText(quote.bidRaw())
            + "     "
            + session().productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
            + "  "
            + session().optionalPriceText(quote.askRaw())
            + "     "
            + session().productLabel("sxb.ui.commodity.mid", "MID", "中间价")
            + "  "
            + TradingTerminalSessionController.priceText(Price.ofRaw(quote.midRaw())),
        WORKSTATION_TEXT,
        3f);
    addFittedPara(
        ui,
        session().productLabel("sxb.ui.commodity.markets", "MARKETS", "参与市场")
            + "  "
            + quote.marketCount()
            + "     "
            + session().productLabel("sxb.ui.commodity.real_daily_bars", "REAL DAILY BARS", "真实日线")
            + "  "
            + (session().productQuoteView.isPresent()
                ? session().productQuoteView.get().history().size()
                : 0),
        WORKSTATION_TEXT,
        3f);
    addFittedPara(
        ui,
        session()
            .productLabel(
                "sxb.ui.commodity.no_volume",
                "No volume is shown because commodity volume is not available from this quote stream.",
                "该报价流没有可靠成交量，因此不显示成交量。"),
        WORKSTATION_MUTED,
        3f);
    // 预留宽度参数供未来状态徽标使用，保持与股票详情相同的文本截断策略。
    if (width < 300f) {
      addFittedPara(
          ui,
          session()
              .productLabel(
                  "sxb.ui.commodity.compact_hint",
                  "Use the market list to switch commodities.",
                  "可通过商品列表切换商品。"),
          WORKSTATION_MUTED,
          2f);
    }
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
    if (!session().isCommodityWorkspaceActive()) {
      buildStockPriceChart(x, y, width, height);
      return;
    }
    boolean compactIndicatorControls = width < 1080f;
    boolean commodityChart = session().isCommodityWorkspaceActive();
    // 周期条和右侧指标条都需要完整文本宽度；窄中栏只保留单周期按钮，避免两排控件抢同一行。
    boolean quickPeriods = width >= 900f;
    if (quickPeriods) {
      PriceChartPeriodV1[] periods = {
        PriceChartPeriodV1.DAY,
        PriceChartPeriodV1.WEEK,
        PriceChartPeriodV1.MONTH,
        PriceChartPeriodV1.YEAR
      };
      float periodX = x + 12f;
      for (PriceChartPeriodV1 period : periods) {
        String periodText = session().chartQuickPeriodText(period);
        float periodWidth = buttonWidthForText(periodText, 38f);
        addWorkstationButtonAt(
            periodX,
            y + 4f,
            periodWidth,
            22f,
            periodText,
            TradingTerminalSessionController.OPTION_CHART_PERIOD_PREFIX + period.name(),
            session().chartPeriod == period ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
            session().chartPeriod == period ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
            true);
        periodX += periodWidth + 2f;
      }
    }
    float controlsRight = x + width - 8f;
    controlsRight =
        addRightAlignedChartControl(
            controlsRight,
            y,
            50f,
            session().chartMode == ChartMode.CANDLE
                ? session().label("sxb.ui.chart.candle", "CANDLE")
                : session().label("sxb.ui.chart.line", "LINE"),
            TradingTerminalSessionController.OPTION_CHART_MODE_CYCLE,
            WORKSTATION_INFO,
            true);
    controlsRight =
        addRightAlignedChartControl(
            controlsRight,
            y,
            46f,
            session().label("sxb.ui.chart.follow", "LATEST"),
            TradingTerminalSessionController.OPTION_CHART_FOLLOW,
            session().chartViewport.isAtLatest() ? WORKSTATION_MUTED : WORKSTATION_ACCENT,
            session().chartViewport.canPanNewer());
    controlsRight =
        addRightAlignedChartControl(
            controlsRight,
            y,
            38f,
            session().label("sxb.ui.chart.reset", "RESET"),
            TradingTerminalSessionController.OPTION_CHART_RESET,
            WORKSTATION_MUTED,
            true);
    if (!commodityChart && compactIndicatorControls) {
      controlsRight =
          addRightAlignedChartControl(
              controlsRight,
              y,
              58f,
              session().chartIndicatorText(),
              TradingTerminalSessionController.OPTION_CHART_INDICATOR_CYCLE,
              session().chartIndicator == PriceChartIndicatorV1.NONE
                  ? WORKSTATION_INFO
                  : WORKSTATION_ACCENT,
              true);
    } else if (!commodityChart) {
      controlsRight =
          addRightAlignedChartControl(
              controlsRight,
              y,
              42f,
              "KDJ",
              TradingTerminalSessionController.OPTION_CHART_KDJ,
              session().chartIndicator == PriceChartIndicatorV1.KDJ
                  ? WORKSTATION_ACCENT
                  : WORKSTATION_INFO,
              true);
      controlsRight =
          addRightAlignedChartControl(
              controlsRight,
              y,
              46f,
              "MACD",
              TradingTerminalSessionController.OPTION_CHART_MACD,
              session().chartIndicator == PriceChartIndicatorV1.MACD
                  ? WORKSTATION_ACCENT
                  : WORKSTATION_INFO,
              true);
      controlsRight =
          addRightAlignedChartControl(
              controlsRight,
              y,
              52f,
              session().productLabel("sxb.ui.chart.activity_short", "VOL", "量"),
              TradingTerminalSessionController.OPTION_CHART_VOLUME,
              session().chartVolumeVisible ? WORKSTATION_ACCENT : WORKSTATION_INFO,
              true);
    }
    if (!quickPeriods) {
      addWorkstationButtonAt(
          controlsRight - 54f,
          y + 4f,
          54f,
          22f,
          session().chartPeriodText(),
          TradingTerminalSessionController.OPTION_CHART_PERIOD_CYCLE,
          WORKSTATION_INFO,
          WORKSTATION_PANEL_ALT,
          true);
    }
    TooltipMakerAPI chart =
        addWorkstationElement(x + 12f, y + 26f, Math.max(180f, width - 108f), 36f, false, false);
    String watchlistToggleText =
        commodityChart
            ? session().productLabel("sxb.ui.commodity.chart_real_quote", "REAL QUOTE", "真实报价")
            : session().watchlistInstrumentIds.contains(session().selectedInstrumentId)
                ? session().label("sxb.ui.watchlist.remove", "移除自选")
                : session().label("sxb.ui.watchlist.add", "加入自选");
    float watchlistToggleWidth = buttonWidthForText(watchlistToggleText, 76f);
    addWorkstationButtonAt(
        x + width - 12f - watchlistToggleWidth,
        y + 28f,
        watchlistToggleWidth,
        22f,
        watchlistToggleText,
        TradingTerminalSessionController.OPTION_WATCHLIST_TOGGLE,
        WORKSTATION_INFO,
        WORKSTATION_PANEL_ALT,
        !commodityChart && session().selectedInstrumentId != null);
    chart.setParaFontDefault();
    if (commodityChart) {
      buildCommodityChartBody(chart, x, y, width, height);
      return;
    }
    if (!session().displaySnapshot().isPresent()) {
      chart.addPara(
          session()
              .label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_MUTED,
          6f);
      return;
    }
    CommittedSnapshotV1 current = session().displaySnapshot().get();
    session().ensureSelectedMarket(current);
    Optional<FillStagedCommitMarketStateV1> selected = session().selectedMarket(current);
    if (!selected.isPresent()) {
      chart.addPara(
          session().label("sxb.ui.order.no_market", "No committed market is available."),
          WORKSTATION_MUTED,
          6f);
      return;
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles =
        session().projectedChartCandles(current, instrumentId);
    if (allCandles.isEmpty()) {
      session().chartViewport = session().chartViewport.withTotalPoints(0);
      chart.addPara(
          session().label("sxb.ui.chart.collecting", "Waiting for committed market ticks."),
          WORKSTATION_MUTED,
          4f);
      return;
    }
    session().ensureChartViewport(instrumentId, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session().visibleChartCandles(allCandles);
    PriceChartVerticalBudgetV1 verticalBudget =
        PriceChartVerticalBudgetV1.resolve(
            height,
            session().chartIndicator != PriceChartIndicatorV1.NONE,
            session().chartVolumeVisible);
    PriceChartRenderSeriesV1 renderSeries = session().chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 priceRange = session().chartPriceRange(renderSeries);
    long minimum = priceRange.minimum();
    long maximum = priceRange.maximum();
    boolean flatHistory = renderSeries.minimumRaw() == renderSeries.maximumRaw();
    PriceChartProjectedSeriesV1.CandleV1 headerCandle =
        session().chartHoveredCandleIndex >= 0
                && session().chartHoveredCandleIndex < visibleCandles.size()
            ? visibleCandles.get(session().chartHoveredCandleIndex)
            : visibleCandles.get(visibleCandles.size() - 1);
    Price open =
        Price.ofRaw(
            session().chartHoveredCandleIndex >= 0
                ? session().chartHoverOpenRaw
                : headerCandle.open());
    long displayHigh =
        session().chartHoveredCandleIndex >= 0 ? session().chartHoverHighRaw : headerCandle.high();
    long displayLow =
        session().chartHoveredCandleIndex >= 0 ? session().chartHoverLowRaw : headerCandle.low();
    Price close =
        Price.ofRaw(
            session().chartHoveredCandleIndex >= 0
                ? session().chartHoverCloseRaw
                : headerCandle.close());
    float chartHeaderWidth = Math.max(180f, width - 108f);
    addFittedPara(
        chart,
        TradingTerminalSessionController.campaignDateText(headerCandle.endDayId())
            + "  O "
            + TradingTerminalSessionController.priceText(open)
            + "  H "
            + TradingTerminalSessionController.priceText(Price.ofRaw(displayHigh))
            + "  L "
            + TradingTerminalSessionController.priceText(Price.ofRaw(displayLow))
            + "  C "
            + TradingTerminalSessionController.priceText(close)
            + "  "
            + TradingTerminalSessionController.priceChangePercent(open, close),
        WORKSTATION_INFO,
        1f,
        chartHeaderWidth);
    chartReadoutLabel =
        addWorkstationTextAt(
            x + 12f,
            y + verticalBudget.topInset() - 14f,
            WorkstationTextBudgetV1.availableWidth(width, 96f),
            16f,
            session().chartReadoutText(),
            WORKSTATION_MUTED,
            false);
    if (flatHistory) {
      addWorkstationTextAt(
          x + 24f,
          y + verticalBudget.topInset() + 5f,
          WorkstationTextBudgetV1.availableWidth(width, 148f),
          18f,
          session().label("sxb.ui.chart.flat_history", "当前只有单一或平坦的已提交样本；K 线保持中性显示。"),
          WORKSTATION_MUTED,
          false);
    }
    chartIndicatorLegendLabel =
        addWorkstationTextAt(
            x + 12f,
            y + height - verticalBudget.bottomInset() - 14f,
            Math.max(160f, width - 120f),
            15f,
            session().chartIndicatorLegendText(),
            WORKSTATION_INFO,
            false);
    List<LabelAPI> priceLabels = new ArrayList<LabelAPI>(3);
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + 2f,
            96f,
            15f,
            TradingTerminalSessionController.priceText(Price.ofRaw(maximum)),
            WORKSTATION_MUTED,
            false));
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + verticalBudget.primaryPlotHeight() * 0.5f,
            96f,
            15f,
            TradingTerminalSessionController.priceText(
                Price.ofRaw(minimum + (maximum - minimum) / 2L)),
            WORKSTATION_MUTED,
            false));
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + verticalBudget.primaryPlotHeight() - 15f,
            96f,
            15f,
            TradingTerminalSessionController.priceText(Price.ofRaw(minimum)),
            WORKSTATION_MUTED,
            false));
    chartPriceAxisLabels = Collections.unmodifiableList(priceLabels);
    chartAxisLabels = buildChartAxisLabels(x, y, width, height, visibleCandles, verticalBudget);
    addWorkstationTextAt(
        x + 12f,
        y + height - 20f,
        WorkstationTextBudgetV1.availableWidth(width, 24f),
        14f,
        chartHelpText(),
        WORKSTATION_MUTED,
        false);
    session().workstationChartVisible = true;
    session().workstationChartInstrumentId = instrumentId;
    workstationChartX = x;
    workstationChartY = y;
    session().workstationChartWidth = width;
    workstationChartHeight = height;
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
                  .emptyMessage(session().label("sxb.ui.order.no_market", "当前没有已提交市场。"))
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
    if (period == PriceChartPeriodV1.DAY) {
      return 0;
    }
    if (period == PriceChartPeriodV1.WEEK) {
      return 1;
    }
    if (period == PriceChartPeriodV1.MONTH) {
      return 2;
    }
    if (period == PriceChartPeriodV1.YEAR) {
      return 3;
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
  }

  /** 商品图表只消费 Rust 已提交日线；没有日线时显示收集状态并保持空白。 */
  void buildCommodityChartBody(TooltipMakerAPI chart, float x, float y, float width, float height) {
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = session().selectedCommodityQuote();
    if (!selected.isPresent()) {
      chart.addPara(
          session().productQuoteReadError == null
              ? session()
                  .productLabel(
                      "sxb.ui.commodity.collecting",
                      "Collecting real commodity quotes. No synthetic chart is shown.",
                      "正在收集真实商品报价，不显示合成图表。")
              : session().productQuoteReadError,
          WORKSTATION_MUTED,
          4f);
      session().workstationChartVisible = false;
      session().workstationChartInstrumentId = null;
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 quote = selected.get();
    String chartIdentity = "commodity:" + quote.key().identity();
    addFittedPara(
        chart,
        session().commodityDisplayName(quote.key())
            + "  "
            + TradingTerminalSessionController.commodityTickText(quote.gameDay(), quote.tick())
            + "     "
            + session().productLabel("sxb.ui.commodity.chart_real_quote", "REAL QUOTE", "真实报价"),
        WORKSTATION_TEXT,
        0f);
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles =
        session().projectedCommodityCandles(quote.key());
    if (allCandles.isEmpty()) {
      session().chartViewport = session().chartViewport.withTotalPoints(0);
      chart.addPara(
          session()
              .productLabel(
                  "sxb.ui.commodity.chart_collecting",
                  "Waiting for real daily bars. No interpolation or random curve is used.",
                  "正在等待真实日线；不使用插值或随机曲线。"),
          WORKSTATION_MUTED,
          4f);
      chartReadoutLabel =
          addWorkstationTextAt(
              x + 12f,
              y + 70f,
              WorkstationTextBudgetV1.availableWidth(width, 96f),
              16f,
              session().productLabel("sxb.ui.commodity.chart_zero_bars", "DAILY BARS 0", "日线 0"),
              WORKSTATION_MUTED,
              false);
      chartIndicatorLegendLabel = null;
      chartAxisLabels = Collections.emptyList();
      session().workstationChartVisible = false;
      session().workstationChartInstrumentId = null;
      return;
    }
    session().ensureChartViewport(chartIdentity, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session().visibleChartCandles(allCandles);
    if (visibleCandles.isEmpty()) {
      session().workstationChartVisible = false;
      session().workstationChartInstrumentId = null;
      return;
    }
    PriceChartVerticalBudgetV1 verticalBudget =
        PriceChartVerticalBudgetV1.resolve(height, false, false);
    PriceChartRenderSeriesV1 series = session().chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 priceRange = session().chartPriceRange(series);
    long minimum = priceRange.minimum();
    long maximum = priceRange.maximum();
    PriceChartProjectedSeriesV1.CandleV1 latest = allCandles.get(allCandles.size() - 1);
    Price open =
        session().chartHoveredCandleIndex >= 0
            ? Price.ofRaw(session().chartHoverOpenRaw)
            : Price.ofRaw(latest.open());
    long displayHigh =
        session().chartHoveredCandleIndex >= 0 ? session().chartHoverHighRaw : latest.high();
    long displayLow =
        session().chartHoveredCandleIndex >= 0 ? session().chartHoverLowRaw : latest.low();
    Price close =
        session().chartHoveredCandleIndex >= 0
            ? Price.ofRaw(session().chartHoverCloseRaw)
            : Price.ofRaw(latest.close());
    PriceChartProjectedSeriesV1.CandleV1 headerCandle =
        session().chartHoveredCandleIndex >= 0
                && session().chartHoveredCandleIndex < visibleCandles.size()
            ? visibleCandles.get(session().chartHoveredCandleIndex)
            : latest;
    addFittedPara(
        chart,
        TradingTerminalSessionController.campaignDateText(headerCandle.endDayId())
            + "  "
            + session().label("sxb.ui.chart.open", "OPEN")
            + " "
            + TradingTerminalSessionController.priceText(open)
            + "   "
            + session().label("sxb.ui.chart.high", "HIGH")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(displayHigh))
            + "   "
            + session().label("sxb.ui.chart.low", "LOW")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(displayLow))
            + "   "
            + session().label("sxb.ui.chart.close", "LAST")
            + " "
            + TradingTerminalSessionController.priceText(close)
            + "   "
            + TradingTerminalSessionController.priceChangePercent(open, close)
            + "   "
            + session().productLabel("sxb.ui.commodity.daily_bars", "DAILY BARS", "日线")
            + " "
            + visibleCandles.size()
            + "/"
            + allCandles.size(),
        WORKSTATION_INFO,
        3f);
    chartReadoutLabel =
        addWorkstationTextAt(
            x + 12f,
            y + verticalBudget.topInset() - 14f,
            WorkstationTextBudgetV1.availableWidth(width, 96f),
            16f,
            session().chartReadoutText(),
            WORKSTATION_MUTED,
            false);
    chartIndicatorLegendLabel =
        addWorkstationTextAt(
            x + 12f,
            y + height - verticalBudget.bottomInset() - 14f,
            Math.max(160f, width - 120f),
            15f,
            session().chartIndicatorLegendText(),
            WORKSTATION_INFO,
            false);
    List<LabelAPI> priceLabels = new ArrayList<LabelAPI>(3);
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + 2f,
            96f,
            15f,
            TradingTerminalSessionController.priceText(Price.ofRaw(maximum)),
            WORKSTATION_MUTED,
            false));
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + verticalBudget.primaryPlotHeight() * 0.5f,
            96f,
            15f,
            TradingTerminalSessionController.priceText(
                Price.ofRaw(minimum + (maximum - minimum) / 2L)),
            WORKSTATION_MUTED,
            false));
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + verticalBudget.primaryPlotHeight() - 15f,
            96f,
            15f,
            TradingTerminalSessionController.priceText(Price.ofRaw(minimum)),
            WORKSTATION_MUTED,
            false));
    chartPriceAxisLabels = Collections.unmodifiableList(priceLabels);
    chartAxisLabels = buildChartAxisLabels(x, y, width, height, visibleCandles, verticalBudget);
    addWorkstationTextAt(
        x + 12f,
        y + height - 20f,
        WorkstationTextBudgetV1.availableWidth(width, 24f),
        14f,
        chartHelpText(),
        WORKSTATION_MUTED,
        false);
    session().workstationChartVisible = true;
    session().workstationChartInstrumentId = chartIdentity;
    workstationChartX = x;
    workstationChartY = y;
    session().workstationChartWidth = width;
    workstationChartHeight = height;
  }

  void buildWorkstationTicket(float x, float y, float width, float height) {
    clearStaleInspectorView();
    clearTradingInspectorView();
    if (session().isCommodityWorkspaceActive()) {
      buildCommodityTicket(x, y, width, height);
      return;
    }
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
  void buildCommodityTicket(float x, float y, float width, float height) {
    TooltipMakerAPI ticket = addWorkstationElement(x, y, width, height, false, false);
    ticket.setParaSmallOrbitron();
    ticket.addPara(
        session().productLabel("sxb.ui.commodity.ticket.title", "COMMODITY DETAIL", "商品详情"),
        WORKSTATION_MUTED,
        0f);
    ticket.setParaFontDefault();
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = session().selectedCommodityQuote();
    if (!selected.isPresent()) {
      ticket.addPara(
          session().productQuoteReadError == null
              ? session()
                  .productLabel(
                      "sxb.ui.commodity.collecting",
                      "Collecting real commodity quotes.",
                      "正在收集真实商品报价。")
              : session().productQuoteReadError,
          WORKSTATION_ACCENT,
          8f);
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 quote = selected.get();
    ticket.addPara(session().commodityDisplayName(quote.key()), WORKSTATION_ACCENT, 1f);
    ticket.addPara(
        session().productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
            + "  "
            + TradingTerminalSessionController.commodityTickText(quote.gameDay(), quote.tick())
            + "\n"
            + session().productLabel("sxb.ui.runtime.bid", "BID", "买价")
            + "  "
            + session().optionalPriceText(quote.bidRaw())
            + "   "
            + session().productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
            + "  "
            + session().optionalPriceText(quote.askRaw())
            + "\n"
            + session().productLabel("sxb.ui.commodity.mid", "MID", "中间价")
            + "  "
            + TradingTerminalSessionController.priceText(Price.ofRaw(quote.midRaw())),
        WORKSTATION_TEXT,
        4f);
    ticket.addPara(
        session().productLabel("sxb.ui.commodity.quantity", "QUANTITY", "数量")
            + "  "
            + session().commodityQuantityDraft
            + "   "
            + session().productLabel("sxb.ui.commodity.mode", "MODE", "模式")
            + "  "
            + session().productLabel("sxb.ui.commodity.cash_settled", "CASH-SETTLED", "现金结算"),
        WORKSTATION_MUTED,
        4f);
    Optional<LiveRuntimeDomainAdapterV1.CommodityBookPositionV1> position =
        session().selectedCommodityPosition();
    if (position.isPresent()) {
      LiveRuntimeDomainAdapterV1.CommodityCashContractViewV1 contract = position.get().contract();
      ticket.addPara(
          session().productLabel("sxb.ui.commodity.position", "LONG POSITION", "多头持仓")
              + "  "
              + position.get().quantity().units()
              + "  "
              + session().productLabel("sxb.ui.commodity.entry", "ENTRY", "开仓")
              + "  "
              + TradingTerminalSessionController.priceText(position.get().entryPrice())
              + "  "
              + session().productLabel("sxb.ui.commodity.expiry", "EXPIRY", "到期")
              + "  "
              + StarsectorCampaignTime.gameDate(contract.expiryGameDay())
              + "  "
              + session().productLabel("sxb.ui.commodity.multiplier", "MULT", "乘数")
              + "  "
              + contract.multiplierUnits().units(),
          WORKSTATION_TEXT,
          5f);
    } else if (session().commodityBookReadError != null) {
      ticket.addPara(session().commodityBookReadError, WORKSTATION_MUTED, 5f);
    }
    if (session().commodityPreview.isPresent()) {
      LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1 preview = session().commodityPreview.get();
      ticket.addPara(
          (session().commodityPreviewClose
                  ? session()
                      .productLabel(
                          "sxb.ui.commodity.close_preview", "FIFO CLOSE PREVIEW", "FIFO 平仓预览")
                  : session()
                      .productLabel("sxb.ui.commodity.open_preview", "LONG OPEN PREVIEW", "多头开仓预览"))
              + "  "
              + session().productLabel("sxb.ui.commodity.notional", "NOTIONAL", "名义金额")
              + " "
              + session().money(preview.notional().minorUnits())
              + "\n"
              + session().productLabel("sxb.ui.commodity.fee", "FEE", "手续费")
              + " "
              + session().money(preview.fee().minorUnits())
              + "   "
              + session().productLabel("sxb.ui.commodity.margin_delta", "MARGIN", "保证金变化")
              + " "
              + session().signedMoney(preview.marginDelta().minorUnits())
              + "\n"
              + session().productLabel("sxb.ui.commodity.cash_delta", "CASH", "现金变化")
              + " "
              + session().signedMoney(preview.cashDelta().minorUnits())
              + "   "
              + session().productLabel("sxb.ui.commodity.realized_pnl", "P&L", "已实现盈亏")
              + " "
              + session().signedMoney(preview.realizedPnl().minorUnits())
              + "\n"
              + session().productLabel("sxb.ui.commodity.required_cash", "REQUIRED CASH", "所需现金")
              + " "
              + session().money(preview.requiredCash().minorUnits())
              + "   "
              + (preview.sufficientCash()
                  ? session().productLabel("sxb.ui.commodity.sufficient", "AVAILABLE", "充足")
                  : session().productLabel("sxb.ui.commodity.insufficient", "INSUFFICIENT", "不足")),
          WORKSTATION_INFO,
          5f);
      ticket.addButton(
          session().productLabel("sxb.ui.commodity.confirm_action", "CONFIRM", "确认"),
          TradingTerminalSessionController.OPTION_COMMODITY_CONFIRM,
          session().directionBuy,
          new Color(24, 48, 34),
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
      ticket.addButton(
          session().productLabel("sxb.ui.commodity.cancel_action", "CANCEL REVIEW", "取消复核"),
          TradingTerminalSessionController.OPTION_COMMODITY_CANCEL_DRAFT,
          WORKSTATION_MUTED,
          WORKSTATION_PANEL_ALT,
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
    } else {
      ticket.addButton(
          session().productLabel("sxb.ui.commodity.edit_quantity", "EDIT QUANTITY", "编辑数量"),
          TradingTerminalSessionController.OPTION_COMMODITY_QUANTITY_EDIT,
          WORKSTATION_ACCENT,
          WORKSTATION_PANEL_ALT,
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
      ticket.addButton(
          session().productLabel("sxb.ui.commodity.preview_open", "PREVIEW LONG OPEN", "预览多头开仓"),
          TradingTerminalSessionController.OPTION_COMMODITY_PREVIEW_OPEN,
          session().directionBuy,
          new Color(24, 48, 34),
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
      if (position.isPresent()) {
        ticket.addButton(
            session()
                .productLabel("sxb.ui.commodity.preview_close", "PREVIEW FIFO CLOSE", "预览 FIFO 平仓"),
            TradingTerminalSessionController.OPTION_COMMODITY_PREVIEW_CLOSE,
            session().directionSell,
            new Color(48, 24, 25),
            Alignment.LMID,
            CutStyle.NONE,
            Math.max(100f, width - 18f),
            22f,
            2f);
      }
    }
    if (session().commodityActionMessage != null) {
      ticket.addPara(
          session().commodityActionMessage,
          session().commodityActionMessageError ? session().directionSell : WORKSTATION_MUTED,
          5f);
    }
    ticket.addPara(
        session()
            .productLabel(
                "sxb.ui.commodity.cash_settlement_note",
                "This is a cash-settled contract. No physical commodity is delivered.",
                "这是现金结算合约，不交付实物商品。"),
        WORKSTATION_MUTED,
        4f);
    ticket.addPara(
        session()
            .productLabel(
                "sxb.ui.commodity.no_volume",
                "No volume is displayed for this quote stream.",
                "该报价流不显示成交量。"),
        WORKSTATION_MUTED,
        4f);
    if (width < 260f) {
      ticket.addPara(
          session()
              .productLabel(
                  "sxb.ui.commodity.compact_hint",
                  "Select another commodity from the market list.",
                  "请从商品列表选择其他商品。"),
          WORKSTATION_MUTED,
          4f);
    }
  }

  void buildTradeTicket(
      float width,
      float height,
      CommittedSnapshotV1 current,
      FillStagedCommitMarketStateV1 market) {
    Map<String, PositionAggregate> positionAggregates =
        TradingTerminalSessionController.aggregatePositions(current.positionLots());
    PositionAggregate displayedPosition = positionAggregates.get(market.snapshot().instrumentId());
    boolean hasDisplayedPosition =
        displayedPosition != null
            && !displayedPosition.overflow
            && displayedPosition.units != 0L
            && displayedPosition.units != Long.MIN_VALUE
            && displayedPosition.costMinor != Long.MIN_VALUE;
    boolean compactHeight = height < 560f;
    int positionCardHeight =
        height < 560f
            ? hasDisplayedPosition ? 204 : 138
            : Math.round(
                Math.min(236f, Math.max(hasDisplayedPosition ? 214f : 142f, height * 0.31f)));
    String instrumentId = market.snapshot().instrumentId();
    List<OrderV2> activeBatches =
        TradingTerminalSessionController.activeAutoBatchOrders(current, instrumentId);
    long ticketQuantity = 0L;
    try {
      ticketQuantity =
          TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parseQuantity(
              session().orderQuantityDraft);
    } catch (IllegalArgumentException ignored) {
      // 草稿无效时只禁用主操作，不在布局阶段抛错。
    }
    Optional<OrderTicketQuantityProjectionV1.EstimateV1> cashReservation =
        session().cashReservationEstimate(market, ticketQuantity);
    boolean insufficientCashForTicket =
        cashReservation.isPresent()
            && cashReservation.get().totalMinorUnits()
                > session().ticketSpendableCashMinorUnits(current);
    session().ensureTicketQuantityLot(market);
    session().ensureMarginPreviewForTicket(current, market);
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
                UiTextAlignment.LEFT),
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
                + TradingTerminalSessionController.bidAskSpreadText(market)
                + "  "
                + (marginEligible && session().ticketFinancing == TicketFinancing.MARGIN_LONG
                    ? session().label("sxb.ui.runtime.available_margin", "可用保证金")
                        + " "
                        + session().ticketAvailableMarginText(current)
                    : session().label("sxb.ui.runtime.cash_free", "可用现金")
                        + " "
                        + session().ticketSpendableCashText(current))));
    if (marginEligible && session().ticketFinancing == TicketFinancing.MARGIN_LONG) {
      long maximumBuyQuantity =
          TradingTerminalSessionController.boundedMaximumBuyQuantity(
              session().ticketMarginPreview == null
                  ? 0L
                  : session().ticketMarginPreview.maxBuyQuantity().units(),
              session().activeLotSize());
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
                    : session().label("sxb.ui.runtime.cash_free", "可用现金")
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
    if (!activeBatches.isEmpty()) {
      long remaining = 0L;
      for (OrderV2 order : activeBatches) {
        remaining =
            TradingTerminalSessionController.saturatedAdd(
                remaining, order.remainingQuantity().units());
      }
      secondarySummary =
          String.format(
              Locale.ROOT,
              session()
                  .label("sxb.ui.ticket.auto_batch_active", "智能委托 %d 笔 · 剩余 %s 股 · 冻结 %s；先撤销再加单"),
              activeBatches.size(),
              Long.toString(remaining),
              session().money(current.account().orderReserved().minorUnits()));
    } else if (insufficientCashForTicket) {
      long spendableCash = session().ticketSpendableCashMinorUnits(current);
      long shortfall;
      try {
        shortfall = Math.subtractExact(cashReservation.get().totalMinorUnits(), spendableCash);
      } catch (ArithmeticException overflow) {
        shortfall = Long.MAX_VALUE;
      }
      secondarySummary =
          String.format(
              Locale.ROOT,
              session().label("sxb.ui.ticket.cash_before_submit", "预计预占 %s · 可用 %s · 不足 %s"),
              session().money(cashReservation.get().totalMinorUnits()),
              session().money(spendableCash),
              session().money(shortfall));
    } else if (session().ticketAutoBatch && session().ticketMode != TicketMode.STOP) {
      secondarySummary =
          session()
              .label("sxb.ui.ticket.auto_batch_summary", "整笔目标交给系统逐日执行；每日最多使用真实流动性百分之十，余额跨日保留");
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
    if (!activeBatches.isEmpty()) {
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
                    activeBatches.isEmpty()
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
            displayedPosition);
    buildTradingTicketView(
        width,
        height,
        TradingWorkstationProductionSceneV1.ticketContent(
            new TradingFormContentV1(groupedBlocks), card, positionCardHeight));
  }

  void buildAccountActionTicket(float width, float height, CommittedSnapshotV1 current) {
    buildTradingPanelView(width, height, accountActionTicketContent(current), 10, 6);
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
    WorkstationRegion region = activeWorkstationRegion;
    if (region == null) {
      throw new IllegalStateException("workstation button requires an active region");
    }
    TooltipMakerAPI holder =
        region.panel.createUIElement(Math.max(24f, width), Math.max(18f, height), false);
    holder.setBgAlpha(0f);
    holder.setActionListenerDelegate((data, source) -> buttonPressed(data));
    holder.setButtonFontDefault();
    String sourceText = text == null ? "" : text;
    ButtonAPI button =
        holder.addButton(
            sourceText,
            actionId,
            textColor,
            backgroundColor,
            Alignment.LMID,
            CutStyle.NONE,
            Math.max(24f, width),
            Math.max(18f, height),
            1f);
    button.setEnabled(enabled);
    button.setQuickMode(true);
    region.addButtonChrome(
        x,
        y,
        width,
        height,
        enabled,
        textColor.equals(WORKSTATION_ACCENT)
            || textColor.equals(session().directionBuy)
            || textColor.equals(session().directionSell));
    PositionAPI position = region.panel.addUIElement(holder).inTL(x - region.x, y - region.y);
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
    TooltipMakerAPI holder =
        region.panel.createUIElement(Math.max(24f, width), Math.max(18f, height), false);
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
            Math.max(24f, width),
            Math.max(18f, height),
            1f);
    button.setEnabled(true);
    button.setQuickMode(true);
    region.addListRowChrome(x, y, width, height, selected, rowIndex);
    PositionAPI position = region.panel.addUIElement(holder).inTL(x - region.x, y - region.y);
    region.addHost(holder);
    positionHitRouter.register(
        UiPositionHitRouterV1.LayerV1.BASE, region.id, position, actionId, true);
    return button;
  }

  void setTicketMarginLeverageFromSlider(int halfUnits, boolean commit) {
    MarginLeverageV1 next =
        MarginLeverageV1.clampToMaximum(
            halfUnits, session().tradingSettings.maximumMarginLeverageHalfUnits());
    MarginLeverageV1 effectiveLeverage = session().effectiveTicketMarginLeverage();
    if (next.equals(effectiveLeverage)) {
      session().ticketMarginLeverage = effectiveLeverage;
      if (commit) {
        renderLocal();
      }
      return;
    }
    session().ticketMarginLeverage = next;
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
        textColor.equals(WORKSTATION_ACCENT) ? new Color(39, 34, 25) : WORKSTATION_PANEL_ALT,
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
    Optional<Price> previous = snapshot.previousCleanMark(instrumentId);
    long delta = 0L;
    String changeText = "-";
    if (previous.isPresent()) {
      try {
        delta = Math.subtractExact(market.snapshot().cleanMark().raw(), previous.get().raw());
        changeText =
            (delta > 0L ? "+" : "")
                + TradingTerminalSessionController.priceDeltaText(delta)
                + "  "
                + TradingTerminalSessionController.priceChangePercent(
                    previous.get(), market.snapshot().cleanMark());
      } catch (ArithmeticException ignored) {
        changeText = "-";
      }
    }
    setStableQuoteText(
        ui,
        state.title,
        TradingTerminalSessionController.priceText(market.snapshot().cleanMark()),
        width);
    setStableQuoteText(ui, state.name, session().instrumentBusinessTitle(instrumentId), width);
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
            + TradingTerminalSessionController.rawPriceText(
                Math.subtractExact(market.snapshot().ask().raw(), market.snapshot().bid().raw()))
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
    long units = 0L;
    BigDecimal cost = BigDecimal.ZERO;
    try {
      for (CashTradingAccountReadViewV1.LotV1 lot : snapshot.positionLots()) {
        if (instrumentId.equals(lot.instrumentId())) {
          units = Math.addExact(units, lot.signedQuantityUnits());
          cost =
              cost.add(
                  lot.costPerUnit()
                      .toBigDecimal()
                      .multiply(BigDecimal.valueOf(lot.signedQuantityUnits())));
        }
      }
    } catch (ArithmeticException overflow) {
      units = -1L;
    }
    if (units > 0L) {
      BigDecimal average =
          cost.divide(BigDecimal.valueOf(units), Money.DECIMAL_SCALE, RoundingMode.HALF_UP);
      setStableQuoteText(
          ui,
          state.position,
          session().label("sxb.ui.runtime.positions", "POSITION")
              + " "
              + units
              + "  "
              + session().label("sxb.ui.workstation.average_cost", "AVG COST")
              + " "
              + average.stripTrailingZeros().toPlainString(),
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
      String ratio =
          riskSnapshot.marginRatioPpm().isPresent()
              ? BigDecimal.valueOf(riskSnapshot.marginRatioPpm().getAsLong(), 4)
                      .stripTrailingZeros()
                      .toPlainString()
                  + "%"
              : "-";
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
    setStableQuoteText(ui, state.title, compactTitle, width);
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

  static Color riskStateColor(CommittedSnapshotV1 snapshot) {
    if (!snapshot.riskResult().isPresent() || !snapshot.riskResult().get().snapshot().isPresent()) {
      return WORKSTATION_ACCENT;
    }
    return riskColor(snapshot.riskResult().get().snapshot().get().status());
  }

  /** 文本回退只展示摘要，不暴露 claim/hash，也不在文本路径合成支付按钮。 */
  void renderDividendText(TextPanelAPI text) {
    if (!session().dividendUiProvider.isPresent()) {
      return;
    }
    text.addPara(session().productLabel("sxb.ui.dividend.title", "Dividends", "分红"), Color.CYAN);
    if (!session().dividendProjection.isPresent()) {
      text.addPara(
          session().dividendReadError == null
              ? session()
                  .productLabel(
                      "sxb.ui.dividend.empty.no_runtime",
                      "No dividend runtime is active.",
                      "当前没有运行中的分红系统。")
              : session().dividendReadError,
          Color.GRAY);
      return;
    }
    DividendUiPresenterV1.ProjectionV1 projection = session().dividendProjection.get();
    text.addPara(session().dividendStateText(projection.state()), Color.LIGHT_GRAY);
    List<DividendUiProvider.DividendActionUiV1> actions =
        TradingTerminalSessionController.limited(projection.actions(), 4);
    for (DividendUiProvider.DividendActionUiV1 action : actions) {
      text.addPara(
          session().instrumentDisplayName(action.instrumentId())
              + "  "
              + session().dividendActionStatusText(action.status())
              + "  "
              + session().productLabel("sxb.ui.dividend.pay_day", "PAY", "支付日")
              + " "
              + action.payDay()
              + "  "
              + session().productLabel("sxb.ui.dividend.per_share", "PER SHARE", "每股")
              + " "
              + session().money(action.amountPerShareMinorUnits()),
          Color.LIGHT_GRAY);
    }
    if (projection.actions().size() > actions.size()) {
      text.addPara(
          session().label("sxb.ui.risk.more", "More")
              + " +"
              + (projection.actions().size() - actions.size()),
          Color.GRAY);
    }
    List<DividendUiPresenterV1.PaymentViewV1> payments =
        TradingTerminalSessionController.limited(projection.paymentItems(), 4);
    for (DividendUiPresenterV1.PaymentViewV1 payment : payments) {
      text.addPara(
          session().instrumentDisplayName(payment.item().instrumentId())
              + "  "
              + session().dividendDirectionText(payment.item().direction())
              + "  "
              + session().money(payment.item().remainingAmountMinorUnits())
              + "  "
              + session().dividendReasonText(payment.reasonCode()),
          payment.canPay() ? Color.GREEN : Color.GRAY);
    }
    if (projection.paymentItems().size() > payments.size()) {
      text.addPara(
          session().label("sxb.ui.risk.more", "More")
              + " +"
              + (projection.paymentItems().size() - payments.size()),
          Color.GRAY);
    }
  }

  TooltipMakerAPI addWorkstationElement(
      float x, float y, float width, float height, boolean scrollable, boolean alternate) {
    WorkstationRegion region = activeWorkstationRegion;
    if (region == null) {
      throw new IllegalStateException("workstation element requires an active region");
    }
    TooltipMakerAPI element =
        region.panel.createUIElement(Math.max(40f, width), Math.max(24f, height), scrollable);
    // 直接 addButton 的宿主同样必须接收输入；统一设置可避免订单页、票据或摘要行漏配。
    element.setForceProcessInput(true);
    element.setActionListenerDelegate((data, source) -> buttonPressed(data));
    element.setParaFontColor(WORKSTATION_TEXT);
    element.setBgAlpha(alternate ? 0.12f : 0f);
    region.panel.addUIElement(element).inTL(x - region.x, y - region.y);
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
      text.addPara(
          session().catalogCompanyDisplayName(entry, session().localization.requestedLocale()),
          Color.CYAN);
      text.addPara(
          session()
              .productLabel(
                  "sxb.ui.company.catalog_unavailable",
                  "Catalog candidate only. No listed instrument, market, equity or news evidence "
                      + "exists in the current save.",
                  "仅为目录候选；当前存档没有对应的上市标的、市场、股本或资讯证据。"),
          Color.LIGHT_GRAY);
      return;
    }
    Optional<FillStagedCommitMarketStateV1> market = session().selectedMarket(runtimeState);
    if (market.isPresent()) {
      text.addPara(
          session().label("sxb.ui.company.subject", "Research subject")
              + ": "
              + session().instrumentDisplayName(market.get().snapshot().instrumentId()),
          Color.CYAN);
      renderCompanyLifecycle(text, runtimeState, market.get());
    }
    if (!session().snapshot.isPresent()) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.company.economy_unavailable",
                  "Campaign company evidence is unavailable."),
          Color.ORANGE);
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
          Color.ORANGE);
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
          Color.ORANGE);
    } else if (lifecycle.cashSettlementReady()) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.company.settlement_ready",
                  "Position is ready for the cash-termination workflow."),
          Color.YELLOW);
    } else if (lifecycle.noResidualPosition()) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.company.settlement_no_position",
                  "No player position remains for termination settlement."),
          Color.LIGHT_GRAY);
    } else if (lifecycle.settled()) {
      text.addPara(
          session()
              .label("sxb.ui.company.settlement_settled", "Instrument settlement is complete."),
          Color.GREEN);
    }
  }

  void renderCommodityDirectoryText(TextPanelAPI text) {
    text.addPara(
        session().productLabel("sxb.ui.commodity.list.title", "COMMODITIES", "商品"), Color.CYAN);
    if (!session().productQuoteProvider.isPresent()) {
      text.addPara(
          session()
              .productLabel(
                  "sxb.ui.commodity.provider_unavailable",
                  "Commodity quote provider is unavailable.",
                  "商品报价接口不可用。"),
          Color.ORANGE);
      return;
    }
    if (!session().productQuoteView.isPresent()) {
      text.addPara(
          session().productQuoteReadError == null
              ? session()
                  .productLabel(
                      "sxb.ui.commodity.collecting",
                      "Collecting real commodity quotes. No synthetic rows are shown.",
                      "正在收集真实商品报价，不显示合成数据。")
              : session().productQuoteReadError,
          Color.LIGHT_GRAY);
      return;
    }
    for (ProductQuoteUiProvider.ProductQuoteV1 quote : session().productQuoteView.get().quotes()) {
      text.addPara(
          session().commodityDisplayName(quote.key())
              + " | "
              + session().productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
              + " "
              + TradingTerminalSessionController.commodityTickText(quote.gameDay(), quote.tick())
              + " | "
              + session().productLabel("sxb.ui.runtime.bid", "BID", "买价")
              + " "
              + session().optionalPriceText(quote.bidRaw())
              + " | "
              + session().productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
              + " "
              + session().optionalPriceText(quote.askRaw())
              + " | "
              + session().productLabel("sxb.ui.commodity.mid", "MID", "中间价")
              + " "
              + TradingTerminalSessionController.priceText(Price.ofRaw(quote.midRaw()))
              + " | "
              + session().productLabel("sxb.ui.commodity.markets", "MARKETS", "参与市场")
              + " "
              + quote.marketCount(),
          Color.LIGHT_GRAY);
    }
  }

  void renderCommodityQuoteText(TextPanelAPI text) {
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = session().selectedCommodityQuote();
    if (!selected.isPresent()) {
      text.addPara(
          session().productQuoteReadError == null
              ? session()
                  .productLabel(
                      "sxb.ui.commodity.read_unavailable",
                      "The selected commodity quote is unavailable.",
                      "所选商品报价不可用。")
              : session().productQuoteReadError,
          Color.ORANGE);
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 quote = selected.get();
    text.addPara(session().commodityDisplayName(quote.key()), Color.CYAN);
    text.addPara(
        session().productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
            + " "
            + TradingTerminalSessionController.commodityTickText(quote.gameDay(), quote.tick())
            + " | "
            + session().productLabel("sxb.ui.runtime.bid", "BID", "买价")
            + " "
            + session().optionalPriceText(quote.bidRaw())
            + " | "
            + session().productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
            + " "
            + session().optionalPriceText(quote.askRaw())
            + " | "
            + session().productLabel("sxb.ui.commodity.mid", "MID", "中间价")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(quote.midRaw())),
        Color.LIGHT_GRAY);
    text.addPara(
        session().productLabel("sxb.ui.commodity.markets", "MARKETS", "参与市场")
            + " "
            + quote.marketCount()
            + " | "
            + session().productLabel("sxb.ui.commodity.real_daily_bars", "REAL DAILY BARS", "真实日线")
            + " "
            + (session().productQuoteView.isPresent()
                ? session().productQuoteView.get().history().size()
                : 0),
        Color.LIGHT_GRAY);
    text.addPara(
        session().productLabel("sxb.ui.commodity.quantity", "QUANTITY", "数量")
            + " "
            + session().commodityQuantityDraft
            + " | "
            + session().productLabel("sxb.ui.commodity.cash_settled", "CASH-SETTLED", "现金结算"),
        Color.CYAN);
    Optional<LiveRuntimeDomainAdapterV1.CommodityBookPositionV1> position =
        session().selectedCommodityPosition();
    if (position.isPresent()) {
      text.addPara(
          session().productLabel("sxb.ui.commodity.position", "LONG POSITION", "多头持仓")
              + " "
              + position.get().quantity().units()
              + " | "
              + session().productLabel("sxb.ui.commodity.entry", "ENTRY", "开仓")
              + " "
              + TradingTerminalSessionController.priceText(position.get().entryPrice())
              + " | "
              + session().productLabel("sxb.ui.commodity.expiry", "EXPIRY", "到期")
              + " "
              + StarsectorCampaignTime.gameDate(position.get().contract().expiryGameDay()),
          Color.LIGHT_GRAY);
    } else if (session().commodityBookReadError != null) {
      text.addPara(session().commodityBookReadError, Color.GRAY);
    }
    if (session().commodityPreview.isPresent()) {
      LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1 preview = session().commodityPreview.get();
      text.addPara(
          (session().commodityPreviewClose
                  ? session()
                      .productLabel(
                          "sxb.ui.commodity.close_preview", "FIFO CLOSE PREVIEW", "FIFO 平仓预览")
                  : session()
                      .productLabel("sxb.ui.commodity.open_preview", "LONG OPEN PREVIEW", "多头开仓预览"))
              + " | "
              + session().productLabel("sxb.ui.commodity.notional", "NOTIONAL", "名义金额")
              + " "
              + session().money(preview.notional().minorUnits())
              + " | "
              + session().productLabel("sxb.ui.commodity.fee", "FEE", "手续费")
              + " "
              + session().money(preview.fee().minorUnits())
              + " | "
              + session().productLabel("sxb.ui.commodity.cash_delta", "CASH", "现金变化")
              + " "
              + session().signedMoney(preview.cashDelta().minorUnits()),
          Color.CYAN);
    }
    if (session().commodityActionMessage != null) {
      text.addPara(
          session().commodityActionMessage,
          session().commodityActionMessageError ? Color.ORANGE : Color.GREEN);
    }
  }

  void renderMarketDirectory(TextPanelAPI text, CommittedSnapshotV1 runtimeState) {
    text.addPara(session().label("sxb.ui.runtime.markets", "Available markets"), Color.CYAN);
    for (String instrumentId : new ArrayList<String>(runtimeState.markets().keySet())) {
      FillStagedCommitMarketStateV1 market = runtimeState.markets().get(instrumentId);
      String marker = instrumentId.equals(session().selectedInstrumentId) ? "> " : "  ";
      text.addPara(
          marker
              + session().instrumentDisplayName(instrumentId)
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
              + session().availabilityText(market.availability()));
    }
  }

  void renderPriceChange(
      TextPanelAPI text, CommittedSnapshotV1 snapshot, FillStagedCommitMarketStateV1 current) {
    Optional<Price> previous = snapshot.previousCleanMark(current.snapshot().instrumentId());
    if (!previous.isPresent()) {
      return;
    }
    long delta;
    try {
      delta = Math.subtractExact(current.snapshot().cleanMark().raw(), previous.get().raw());
    } catch (ArithmeticException overflow) {
      return;
    }
    String sign = delta > 0L ? "+" : "";
    text.addPara(
        session().label("sxb.ui.runtime.change", "Change") + ": " + sign + session().money(delta),
        directionColor(delta));
  }

  void renderRisk(TextPanelAPI text, CommittedSnapshotV1 snapshot) {
    Optional<RiskAccountProjectionReadViewV1> projectionOptional =
        session().riskAccountProjection(snapshot);
    if (!projectionOptional.isPresent()) {
      text.addPara(
          session().label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + session().label("sxb.ui.risk.unavailable", "Risk projection unavailable"),
          Color.ORANGE);
      return;
    }
    RiskAccountProjectionReadViewV1 projection = projectionOptional.get();
    if (!projection.riskSnapshot().isPresent()) {
      text.addPara(
          session().label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + session().riskUnavailableReasonText(projection.unavailableReason()),
          Color.ORANGE);
    } else {
      StockRiskSnapshotV1 risk = projection.riskSnapshot().get();
      text.addPara(
          session().label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + session().riskStatusText(risk.status())
              + " | "
              + session().label("sxb.ui.runtime.margin_ratio", "Margin ratio")
              + ": "
              + session().marginRatioText(risk)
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
          Color.LIGHT_GRAY);
    }
    if (projection.borrowDataUnavailable()) {
      text.addPara(
          session().label("sxb.ui.risk.borrow_unavailable", "Borrow data could not be read."),
          Color.ORANGE);
    } else if (session().selectedInstrumentId == null) {
      text.addPara(
          session()
              .label(
                  "sxb.ui.risk.select_instrument",
                  "Select an instrument to inspect its borrow market."),
          Color.LIGHT_GRAY);
    } else if (projection.borrowPools().isEmpty()) {
      text.addPara(
          session()
              .label("sxb.ui.risk.borrow_empty", "No borrow pool for the selected instrument."),
          Color.LIGHT_GRAY);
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
          projection.buyInRequiredContractCount() > 0L ? Color.ORANGE : Color.LIGHT_GRAY);
      text.addPara(
          session().label("sxb.ui.risk.contracts", "Visible contracts")
              + ": "
              + projection.borrowContracts().size(),
          Color.LIGHT_GRAY);
    }
    text.addPara(
        session().label("sxb.ui.risk.active_orders", "Active risk orders")
            + ": "
            + projection.activeRiskOrderCount(),
        Color.LIGHT_GRAY);
  }

  void renderActiveOrders(TextPanelAPI text, List<OrderReadViewV1> activeOrders) {
    if (activeOrders.isEmpty()) {
      return;
    }
    text.addPara(session().label("sxb.ui.orders.section", "Working orders"), Color.CYAN);
    List<OrderReadViewV1> shown =
        TradingTerminalSessionController.limited(
            activeOrders, session().displaySettings.visibleOrderLimit());
    for (OrderReadViewV1 view : shown) {
      long filled =
          Math.subtractExact(
              view.order().requestedQuantity().units(), view.order().remainingQuantity().units());
      StringBuilder line =
          new StringBuilder("  ")
              .append(session().sideText(view.order().side()))
              .append(" ")
              .append(session().orderTypeText(view.order().orderType()))
              .append("  ")
              .append(session().instrumentDisplayName(view.order().instrumentId()))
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
      text.addPara(line.toString());
    }
    if (activeOrders.size() > shown.size()) {
      text.addPara(
          session().label("sxb.ui.risk.more", "More") + " +" + (activeOrders.size() - shown.size()),
          Color.GRAY);
    }
  }

  void renderRecentFills(TextPanelAPI text, List<CashTradingAccountReadViewV1.FillV1> fills) {
    if (fills.isEmpty()) {
      return;
    }
    text.addPara(session().label("sxb.ui.orders.fills", "Recent fills"), Color.CYAN);
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      text.addPara(
          "  "
              + session().sideText(fill.side())
              + " "
              + session().instrumentDisplayName(fill.instrumentId())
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
              + fill.transactionTick());
    }
  }

  void renderFeedback(TextPanelAPI text) {
    if (session().feedback == null || session().feedback.isEmpty()) {
      return;
    }
    text.addPara(session().feedback, session().feedbackError ? Color.ORANGE : Color.GREEN);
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
    text.addPara(line.toString(), warning ? Color.ORANGE : Color.LIGHT_GRAY);
  }

  void renderSnapshot(TextPanelAPI text, GameEconomySnapshot value) {
    GameRuntimeIdentity identity = value.identity();
    text.addPara(
        session().label("sxb.ui.readonly.label.game", "Game")
            + ": "
            + identity.gameVersion()
            + "    "
            + session().label("sxb.ui.readonly.label.date", "Date")
            + ": "
            + identity.gameDate());
    text.addPara(
        session().label("sxb.ui.readonly.label.player", "Player")
            + ": "
            + identity.playerName()
            + "    "
            + session().label("sxb.ui.readonly.label.faction", "Faction")
            + ": "
            + identity.playerFaction()
            + "    "
            + session().label("sxb.ui.readonly.label.iron_mode", "Iron mode")
            + ": "
            + (identity.ironMode()
                ? session().label("sxb.ui.readonly.value.yes", "Yes")
                : session().label("sxb.ui.readonly.value.no", "No")));
    text.addPara(
        session().label("sxb.ui.readonly.label.seed", "Seed")
            + ": "
            + identity.campaignSeed()
            + "    "
            + session().label("sxb.ui.readonly.label.difficulty", "Difficulty")
            + ": "
            + identity.difficulty());
    text.addPara(
        session().label("sxb.ui.readonly.label.factions", "Factions")
            + ": "
            + value.factionCount()
            + "    "
            + session().label("sxb.ui.readonly.label.visible_markets", "Visible markets")
            + ": "
            + value.visibleMarketCount()
            + "    "
            + session().label("sxb.ui.readonly.label.hidden_markets", "Hidden markets")
            + ": "
            + value.hiddenMarketCount()
            + "    "
            + session().label("sxb.ui.readonly.label.condition_markets", "Condition-only markets")
            + ": "
            + value.conditionOnlyMarketCount()
            + "    "
            + session().label("sxb.ui.readonly.label.failed_reads", "Failed reads")
            + ": "
            + value.failedMarketCount());
    text.addPara(
        session().label("sxb.ui.readonly.label.industry_instances", "Industry instances")
            + ": "
            + value.industryInstanceCount()
            + "    "
            + session().label("sxb.ui.readonly.label.industry_types", "Industry types")
            + ": "
            + value.uniqueIndustryCount()
            + "    "
            + session().label("sxb.ui.readonly.label.economic_commodities", "Economic commodities")
            + ": "
            + value.economicCommodityCount());
    String classificationHash = value.classification().classificationHash();
    text.addPara(
        session().label("sxb.ui.readonly.label.semantic_classified", "Classified industries")
            + ": "
            + value.classification().classifiedCount()
            + "    "
            + session()
                .label("sxb.ui.readonly.label.semantic_unclassified", "Unclassified industries")
            + ": "
            + value.classification().unclassifiedCount()
            + "    "
            + session()
                .label("sxb.ui.readonly.label.semantic_conflicts", "Classification conflicts")
            + ": "
            + value.classification().conflictCount()
            + "    "
            + session().label("sxb.ui.readonly.label.classification_hash", "Classification hash")
            + ": "
            + classificationHash.substring(0, Math.min(12, classificationHash.length())));
    if (!value.sourceModIds().isEmpty()) {
      text.addPara(
          session().label("sxb.ui.readonly.label.detected_mods", "Detected source mods")
              + ": "
              + joinLimited(
                  value.sourceModIds(), session().displaySettings.visibleIndustryLimit()));
    }
    if (!session().displaySettings.showEconomyPreview()) {
      return;
    }
    text.addPara(
        session().label("sxb.ui.readonly.label.market_preview", "Market preview")
            + " ("
            + Math.min(session().displaySettings.visibleMarketLimit(), value.markets().size())
            + "/"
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
    if (!value.industryIds().isEmpty()) {
      text.addPara(
          session().label("sxb.ui.readonly.label.detected_industries", "Detected industry types")
              + ": "
              + joinLimited(value.industryIds(), session().displaySettings.visibleIndustryLimit())
              + "    "
              + session()
                  .label(
                      "sxb.ui.readonly.note.modded_retained",
                      "Modded and unknown identifiers are retained for compatibility."));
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

  abstract void drawHeaderSegments(float alpha);

  abstract void drawWorkstationPortholeFrame(UiRect hole, float alpha, long animationTimeNanos);

  abstract void drawRoundedBounds(
      Color color, TradingWorkstationLayoutV1.Bounds bounds, float alpha, float radius);

  abstract void drawWorkstationPanelOutline(TradingWorkstationLayoutV1.Bounds bounds, float alpha);

  abstract void drawRoundedSolidBounds(
      Color color, TradingWorkstationLayoutV1.Bounds bounds, float alpha, float radius);

  abstract void drawWorkstationHoverAccents(float alphaMult);

  abstract void drawWorkstationChart(float alphaMult);

  abstract Optional<CommittedSnapshotV1> renderRuntimeSession(TextPanelAPI text);

  abstract void configureWorkstationEscapeOption();

  abstract void rebuildWorkstation();

  abstract void configureOptions(Optional<CommittedSnapshotV1> current);
}
