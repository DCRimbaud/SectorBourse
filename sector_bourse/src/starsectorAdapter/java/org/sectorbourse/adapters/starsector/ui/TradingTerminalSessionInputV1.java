/*
 * 职责：处理交易终端动作 ID、票据/钱包/公司/图表命令、模态草稿和 UI 刷新请求。
 * 边界：只把玩家意图转换为现有命令端口调用；校验、成交和持久化真值仍归 Rust。
 * 线程/生命周期：只由战役主线程上的 TradingTerminalSessionController 持有与释放。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.trading.OrderTicketQuantityProjectionV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.AdvancedOrderSpecV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;
import org.sectorbourse.ui.CampaignPauseIntentV1;
import org.sectorbourse.ui.MarketPerformancePeriodV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartViewportPresetV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

abstract class TradingTerminalSessionInputV1 extends TradingTerminalSessionPresenterV1 {
  /** 滚轮缩放只改变本地视口，当前区域下一帧即可重绘，不重建 Tooltip 控件树。 */
  void updateChartViewportWithoutRebuild(PriceChartViewportV1 next) {
    if (next.equals(chartViewport)) {
      return;
    }
    chartViewport = next;
    clearChartHover();
  }

  void handleOptionSelected(String optionText, Object optionData) {
    // 数值输入由 retained Modal 层独占输入；只允许引擎全局关闭动作取消当前编辑。
    if (companyCatalogMigrationModalOpen) {
      if (OPTION_COMPANY_MIGRATION_CONFIRM.equals(optionData)) {
        confirmCompanyCatalogMigration();
        return;
      }
      if (OPTION_COMPANY_MIGRATION_REFRESH.equals(optionData)) {
        refreshCompanyCatalogMigrationFromModal();
        return;
      }
      if (OPTION_COMPANY_MIGRATION_CLOSE.equals(optionData) || OPTION_CLOSE.equals(optionData)) {
        closeCompanyCatalogMigrationModal();
      }
      return;
    }
    if (OPTION_COMPANY_MIGRATION_REVIEW.equals(optionData)) {
      openCompanyCatalogMigrationModal();
      return;
    }
    if (numericInputTarget != null) {
      if (OPTION_CLOSE.equals(optionData)) {
        cancelNumericInput();
      }
      return;
    }
    if (exitPlanModalOpen) {
      if (OPTION_CLOSE.equals(optionData)) {
        closeExitPlanModal();
        return;
      }
      if (!isExitPlanAction(optionData)) {
        return;
      }
    }
    if (OPTION_EXPORT_DIAGNOSTICS.equals(optionData)) {
      exportDiagnostics();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_DIVIDEND_PAY_PREFIX)) {
      selectDividendPayment(((String) optionData).substring(OPTION_DIVIDEND_PAY_PREFIX.length()));
      return;
    }
    if (OPTION_DIVIDEND_CONFIRM.equals(optionData)) {
      confirmDividendPayment();
      return;
    }
    if (OPTION_DIVIDEND_CANCEL.equals(optionData)) {
      pendingDividendClaimId = null;
      dividendActionMessage = null;
      dividendActionMessageError = false;
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_BUY.equals(optionData)) {
      ticketSide = TicketSide.BUY;
      ticketCloseMode = false;
      if (ticketFinancing == TicketFinancing.SHORT_OPEN
          || ticketFinancing == TicketFinancing.SHORT_CLOSE) {
        ticketFinancing = TicketFinancing.CASH;
      }
      if (ticketMode == TicketMode.STOP) {
        ticketMode = TicketMode.MARKET;
        orderPriceDraft = "";
      }
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_SELL.equals(optionData)) {
      ticketSide = TicketSide.SELL;
      ticketCloseMode = false;
      if (ticketMode == TicketMode.STOP) {
        ticketMode = TicketMode.MARKET;
        orderPriceDraft = "";
      }
      ticketFinancing =
          tradingSettings.shortSellingEnabled() ? TicketFinancing.SHORT_OPEN : TicketFinancing.CASH;
      ui().renderLocal();
      return;
    }
    if (OPTION_POSITION_EXIT_PLAN.equals(optionData)) {
      openExitPlanModal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_EXIT_PLAN_MODE_PREFIX)) {
      exitPlanMode =
          ExitPlanMode.parse(
              ((String) optionData).substring(OPTION_EXIT_PLAN_MODE_PREFIX.length()));
      exitPlanTriggerBasis =
          exitPlanMode == ExitPlanMode.TRAILING_STOP
              ? ExitPlanTriggerBasis.ABSOLUTE_PRICE
              : ExitPlanTriggerBasis.RETURN_PERCENT;
      exitPlanError = null;
      exitPlanPriceDraft = defaultExitPlanPriceText();
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_EXIT_PLAN_BASIS_PREFIX)) {
      exitPlanTriggerBasis =
          ExitPlanTriggerBasis.parse(
              ((String) optionData).substring(OPTION_EXIT_PLAN_BASIS_PREFIX.length()));
      exitPlanPriceDraft = defaultExitPlanPriceText();
      exitPlanError = null;
      ui().renderLocal();
      return;
    }
    if (OPTION_EXIT_PLAN_PRICE_EDIT.equals(optionData)) {
      ui().openNumericInput(NumericInputTarget.EXIT_PLAN_PRICE);
      return;
    }
    if (OPTION_EXIT_PLAN_PERCENT_EDIT.equals(optionData)) {
      ui().openNumericInput(NumericInputTarget.EXIT_PLAN_PERCENT);
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_EXIT_PLAN_DISTANCE_PREFIX)) {
      int bps =
          Integer.parseInt(
              ((String) optionData).substring(OPTION_EXIT_PLAN_DISTANCE_PREFIX.length()));
      exitPlanTrailingDistanceBps = bps;
      exitPlanPriceDraft = exitPlanPriceFromDistance(bps);
      exitPlanError = null;
      ui().renderLocal();
      return;
    }
    if (OPTION_EXIT_PLAN_TIF_DAY.equals(optionData)
        || OPTION_EXIT_PLAN_TIF_GTC.equals(optionData)) {
      orderTimeInForce =
          OPTION_EXIT_PLAN_TIF_DAY.equals(optionData) ? TimeInForce.DAY : TimeInForce.GTC;
      ui().renderLocal();
      return;
    }
    if (OPTION_EXIT_PLAN_APPLY.equals(optionData)) {
      submitExitPlan();
      return;
    }
    if (OPTION_EXIT_PLAN_CANCEL.equals(optionData)) {
      closeExitPlanModal();
      return;
    }
    if (OPTION_POSITION_CLOSE.equals(optionData)) {
      preparePositionCloseDraft(100);
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_POSITION_CLOSE_RATIO_PREFIX)) {
      int percent =
          Integer.parseInt(
              ((String) optionData).substring(OPTION_POSITION_CLOSE_RATIO_PREFIX.length()));
      preparePositionCloseDraft(percent);
      return;
    }
    if (OPTION_TICKET_SHORT.equals(optionData)) {
      if (tradingSettings.shortSellingEnabled()
          && ticketSide == TicketSide.SELL
          && ticketMode != TicketMode.STOP) {
        ticketFinancing =
            ticketFinancing == TicketFinancing.SHORT_OPEN
                ? TicketFinancing.CASH
                : TicketFinancing.SHORT_OPEN;
      }
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_COVER.equals(optionData)) {
      if (ticketSide == TicketSide.BUY) {
        ticketFinancing =
            ticketFinancing == TicketFinancing.SHORT_CLOSE
                ? TicketFinancing.CASH
                : TicketFinancing.SHORT_CLOSE;
      }
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_MARGIN_TOGGLE.equals(optionData)) {
      if (tradingSettings.marginLongEnabled()
          && ticketSide == TicketSide.BUY
          && ticketMode != TicketMode.STOP) {
        ticketFinancing =
            ticketFinancing == TicketFinancing.CASH
                ? TicketFinancing.MARGIN_LONG
                : TicketFinancing.CASH;
      } else {
        ticketFinancing = TicketFinancing.CASH;
      }
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_CYCLE_MODE.equals(optionData)) {
      ticketMode = ticketMode.next();
      if (ticketMode == TicketMode.STOP) {
        ticketSide = TicketSide.SELL;
        ticketFinancing = TicketFinancing.CASH;
      }
      orderPriceDraft = "";
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_MODE_MARKET.equals(optionData)
        || OPTION_TICKET_MODE_LIMIT.equals(optionData)
        || OPTION_TICKET_MODE_STOP.equals(optionData)) {
      if (OPTION_TICKET_MODE_MARKET.equals(optionData)) {
        ticketMode = TicketMode.MARKET;
      } else if (OPTION_TICKET_MODE_LIMIT.equals(optionData)) {
        ticketMode = TicketMode.LIMIT;
      } else {
        ticketMode = TicketMode.STOP;
        ticketSide = TicketSide.SELL;
        ticketFinancing = TicketFinancing.CASH;
        ticketCloseMode = true;
      }
      orderPriceDraft = "";
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_AUTO_BATCH.equals(optionData)) {
      ticketAutoBatch = !ticketAutoBatch;
      if (ticketAutoBatch) {
        orderTimeInForce = TimeInForce.GTC;
      }
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_CANCEL_AUTO_BATCH.equals(optionData)) {
      cancelAutoBatchOrdersForSelectedInstrument();
      return;
    }
    if (OPTION_TICKET_TIF_DAY.equals(optionData) || OPTION_TICKET_TIF_GTC.equals(optionData)) {
      ticketAutoBatch = false;
      orderTimeInForce =
          OPTION_TICKET_TIF_DAY.equals(optionData) ? TimeInForce.DAY : TimeInForce.GTC;
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_FILL_QUANTITY.equals(optionData)) {
      fillTicketQuantityToPosition();
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_QUANTITY_EDIT.equals(optionData)) {
      openNativeQuantityEditor();
      return;
    }
    if (OPTION_TICKET_QUANTITY_MINUS.equals(optionData)
        || OPTION_TICKET_QUANTITY_PLUS.equals(optionData)) {
      adjustTicketQuantity(OPTION_TICKET_QUANTITY_MINUS.equals(optionData) ? -1L : 1L);
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_PRICE_EDIT.equals(optionData)) {
      openNativePriceEditor();
      return;
    }
    if (OPTION_TICKET_PRICE_LAST.equals(optionData)) {
      fillConditionalPriceToCurrentMark();
      ui().renderLocal();
      return;
    }
    if (OPTION_TICKET_PRICE_MINUS.equals(optionData)
        || OPTION_TICKET_PRICE_PLUS.equals(optionData)) {
      adjustConditionalPrice(OPTION_TICKET_PRICE_MINUS.equals(optionData) ? -1L : 1L);
      ui().renderLocal();
      return;
    }
    if (OPTION_CHART_LINE.equals(optionData) || OPTION_CHART_CANDLE.equals(optionData)) {
      chartMode = OPTION_CHART_LINE.equals(optionData) ? ChartMode.LINE : ChartMode.CANDLE;
      clearChartHover();
      ui().renderLocal();
      return;
    }
    if (OPTION_CHART_RESET.equals(optionData)) {
      chartViewport = chartViewport.reset();
      chartPriceViewport = PriceChartPriceViewportV1.initial();
      chartViewportPreset = null;
      clearChartHover();
      ui().rebuildChartRegion();
      return;
    }
    if (OPTION_CHART_FOLLOW.equals(optionData)) {
      chartViewport = chartViewport.followLatest();
      clearChartHover();
      ui().rebuildChartRegion();
      return;
    }
    if (OPTION_CHART_RANGE_1M.equals(optionData)
        || OPTION_CHART_RANGE_3M.equals(optionData)
        || OPTION_CHART_RANGE_1Y.equals(optionData)
        || OPTION_CHART_RANGE_ALL.equals(optionData)) {
      applyChartViewportPreset((String) optionData);
      return;
    }
    if (OPTION_CHART_PERIOD_CYCLE.equals(optionData)) {
      PriceChartPeriodV1 nextPeriod =
          isCommodityWorkspaceActive()
              ? nextCommodityChartPeriod(chartPeriod)
              : nextChartPeriod(chartPeriod);
      recordChartPeriodChange(nextPeriod);
      chartPeriod = nextPeriod;
      chartViewport = PriceChartViewportV1.initial(0);
      chartPriceViewport = PriceChartPriceViewportV1.initial();
      chartViewportPreset = null;
      clearChartHover();
      ui().rebuildChartRegion();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_CHART_PERIOD_PREFIX)) {
      PriceChartPeriodV1 requested =
          PriceChartPeriodV1.valueOf(
              ((String) optionData).substring(OPTION_CHART_PERIOD_PREFIX.length()));
      PriceChartPeriodV1 nextPeriod = normalizeRequestedChartPeriod(requested);
      recordChartPeriodChange(nextPeriod);
      chartPeriod = nextPeriod;
      chartViewport = PriceChartViewportV1.initial(0);
      chartPriceViewport = PriceChartPriceViewportV1.initial();
      chartViewportPreset = null;
      clearChartHover();
      ui().rebuildChartRegion();
      return;
    }
    if (OPTION_CHART_INDICATOR_CYCLE.equals(optionData)) {
      chartIndicator =
          isCommodityWorkspaceActive()
              ? PriceChartIndicatorV1.NONE
              : nextChartIndicator(chartIndicator);
      clearChartHover();
      ui().rebuildChartRegion();
      return;
    }
    if (OPTION_CHART_VOLUME.equals(optionData)
        || OPTION_CHART_MACD.equals(optionData)
        || OPTION_CHART_KDJ.equals(optionData)) {
      if (isCommodityWorkspaceActive()) {
        chartIndicator = PriceChartIndicatorV1.NONE;
        ui().rebuildChartRegion();
        return;
      }
      if (OPTION_CHART_VOLUME.equals(optionData)) {
        chartVolumeVisible = !chartVolumeVisible;
        clearChartHover();
        ui().rebuildChartRegion();
        return;
      }
      chartIndicator =
          OPTION_CHART_MACD.equals(optionData)
              ? PriceChartIndicatorV1.MACD
              : PriceChartIndicatorV1.KDJ;
      clearChartHover();
      ui().rebuildChartRegion();
      return;
    }
    if (OPTION_CHART_MODE_CYCLE.equals(optionData)) {
      chartMode = chartMode == ChartMode.CANDLE ? ChartMode.LINE : ChartMode.CANDLE;
      clearChartHover();
      ui().renderLocal();
      return;
    }
    if (OPTION_MARKET_PREVIOUS_PAGE.equals(optionData)) {
      ui().shiftMarketPage(-1);
      return;
    }
    if (OPTION_MARKET_NEXT_PAGE.equals(optionData)) {
      ui().shiftMarketPage(1);
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_ASSET_FILTER_PREFIX)) {
      AssetFilter requested =
          AssetFilter.valueOf(((String) optionData).substring(OPTION_ASSET_FILTER_PREFIX.length()));
      requested = stockOnlyAssetFilter(requested);
      if (requested != AssetFilter.FUTURES) {
        selectedCommodityKey = null;
        commodityPreview = Optional.empty();
        commodityActionMessage = null;
        commodityBook = Optional.empty();
        commodityBookIdentity = null;
        commodityBookAuthoritySequence = -1L;
      }
      if (requested != assetFilter) {
        assetFilterSlideFrom = assetFilter;
        assetFilterSlideStartNanos = System.nanoTime();
        marketRegionRebuildRequested = true;
        marketPage = 0;
        marketScreenerPage = 0;
        marketSectorFilter = null;
      }
      assetFilter = requested;
      productQuoteRefreshRequested = requested == AssetFilter.FUTURES;
      ui().renderLocal();
      return;
    }
    if (OPTION_MARKET_SORT_CHANGE.equals(optionData)
        || OPTION_MARKET_SORT_MARKET_CAP.equals(optionData)) {
      marketSort =
          OPTION_MARKET_SORT_CHANGE.equals(optionData) ? MarketSort.CHANGE : MarketSort.MARKET_CAP;
      marketRegionRebuildRequested = true;
      marketPage = 0;
      marketScreenerPage = 0;
      ui().renderLocal();
      return;
    }
    if (OPTION_MARKET_GROUP_FACTION.equals(optionData)) {
      marketGroupByFaction = !marketGroupByFaction;
      marketPage = 0;
      marketScreenerPage = 0;
      marketRegionRebuildRequested = true;
      ui().renderLocal();
      return;
    }
    if (OPTION_MARKET_PERIOD_CYCLE.equals(optionData)) {
      cycleMarketPerformancePeriod();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_MARKET_SCREENER_VIEW_PREFIX)) {
      MarketScreenerContentV1.ViewV1 requested =
          MarketScreenerContentV1.ViewV1.valueOf(
              ((String) optionData).substring(OPTION_MARKET_SCREENER_VIEW_PREFIX.length()));
      if (requested != marketScreenerMode) {
        marketScreenerMode = requested;
        marketScreenerPage = 0;
        ui().renderLocal();
      }
      return;
    }
    if (OPTION_MARKET_SCREENER_PREVIOUS.equals(optionData)) {
      ui().shiftMarketScreenerPage(-1);
      return;
    }
    if (OPTION_MARKET_SCREENER_NEXT.equals(optionData)) {
      ui().shiftMarketScreenerPage(1);
      return;
    }
    if (OPTION_MARKET_SCREENER_CLEAR_SECTOR.equals(optionData)) {
      if (marketSectorFilter != null) {
        marketSectorFilter = null;
        marketScreenerPage = 0;
        ui().renderLocal();
      }
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_MARKET_SCREENER_SECTOR_PREFIX)) {
      String sectorId =
          ((String) optionData).substring(OPTION_MARKET_SCREENER_SECTOR_PREFIX.length());
      marketSectorFilter = sectorId.isEmpty() ? null : sectorId;
      marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
      marketScreenerPage = 0;
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_MARKET_SCREENER_SELECT_PREFIX)) {
      selectedCommodityKey = null;
      selectInstrument(
          ((String) optionData).substring(OPTION_MARKET_SCREENER_SELECT_PREFIX.length()));
      ui().renderLocal();
      return;
    }
    if (OPTION_COMPANY_SEARCH_APPLY.equals(optionData)) {
      companyListPage = 0;
      if (ui().refreshCompanyRailContentInPlace()) {
        return;
      }
      marketRegionRebuildRequested = true;
      ui().renderLocal();
      return;
    }
    if (OPTION_COMPANY_FACTION_CYCLE.equals(optionData)) {
      cycleCompanyFactionFilter();
      return;
    }
    if (OPTION_COMPANY_INDUSTRY_CYCLE.equals(optionData)) {
      cycleCompanyIndustryFilter();
      return;
    }
    if (OPTION_COMPANY_STATUS_CYCLE.equals(optionData)) {
      cycleCompanyStatusFilter();
      return;
    }
    if (OPTION_COMPANY_CLEAR_FILTERS.equals(optionData)) {
      companySearchState.clear();
      companySearchState.blur();
      companyFactionFilterId = null;
      companyIndustryFilterId = null;
      companyStatusFilter = null;
      companyListPage = 0;
      ui().setCompanyRailSearchText("");
      if (ui().refreshCompanyRailContentInPlace()) {
        return;
      }
      marketRegionRebuildRequested = true;
      ui().renderLocal();
      return;
    }
    if (OPTION_ORDER_FILTER_CYCLE.equals(optionData)) {
      orderFilter = orderFilter.next();
      selectedOrderId = null;
      ui().renderLocal();
      return;
    }
    if (OPTION_ORDER_HISTORY_TOGGLE.equals(optionData)) {
      terminalOrderHistory = !terminalOrderHistory;
      orderFilter = OrderFilter.ALL;
      selectedOrderId = null;
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_SELECT_ORDER_PREFIX)) {
      selectedOrderId = ((String) optionData).substring(OPTION_SELECT_ORDER_PREFIX.length());
      openCompactInspector();
      ui().renderLocal();
      return;
    }
    if (OPTION_ACCOUNT_ACTIVITY_PREVIOUS.equals(optionData)) {
      accountActivityPage = Math.max(0, accountActivityPage - 1);
      ui().renderLocal();
      return;
    }
    if (OPTION_ACCOUNT_ACTIVITY_NEXT.equals(optionData)) {
      accountActivityPage++;
      ui().renderLocal();
      return;
    }
    if (OPTION_COMPANY_NEWS_PREVIOUS.equals(optionData)) {
      companyNewsPage = Math.max(0, companyNewsPage - 1);
      ui().renderLocal();
      return;
    }
    if (OPTION_COMPANY_NEWS_NEXT.equals(optionData)) {
      companyNewsPage++;
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_ACCOUNT_ACTIVITY_PREFIX)) {
      AccountActivityMode requested =
          AccountActivityMode.fromId(
              ((String) optionData).substring(OPTION_ACCOUNT_ACTIVITY_PREFIX.length()));
      if (requested != null) {
        accountActivityMode = requested;
        accountActivityPage = 0;
        ui().renderLocal();
      }
      return;
    }
    if (OPTION_WATCHLIST_TOGGLE.equals(optionData)) {
      toggleSelectedWatchlistInstrument();
      return;
    }
    if (OPTION_TOGGLE_CAMPAIGN_PAUSE.equals(optionData)) {
      toggleCampaignPause();
      return;
    }
    if (OPTION_TICKET_PREVIEW.equals(optionData)) {
      submitCurrentTicket();
      return;
    }
    if (OPTION_WORKSPACE_BACK.equals(optionData)) {
      navigation = navigation.back();
      workstationInspectorOpen = true;
      workstationRebuildPending = nativeWorkstation;
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String && ((String) optionData).startsWith(OPTION_WORKSPACE_PREFIX)) {
      String workspaceId = ((String) optionData).substring(OPTION_WORKSPACE_PREFIX.length());
      WorkspaceId target = parseWorkspace(workspaceId);
      if (displaySettings.canNavigateTo(target)) {
        if (target != WorkspaceId.INSTRUMENT && target != WorkspaceId.MARKETS) {
          selectedCommodityKey = null;
        }
        if (assetFilter == AssetFilter.FUTURES
            && (target == WorkspaceId.MARKETS || target == WorkspaceId.INSTRUMENT)) {
          productQuoteRefreshRequested = true;
        }
        if (target == WorkspaceId.COMPANY_RESEARCH && dividendUiProvider.isPresent()) {
          dividendRefreshRequested = true;
        }
        boolean changed = navigation.current() != target;
        navigation = navigation.select(target);
        if (changed) {
          workstationInspectorOpen = true;
          if (target == WorkspaceId.MARKETS) {
            marketScreenerPage = 0;
            marketSectorFilter = null;
            if (assetFilter == AssetFilter.WATCHLIST) {
              assetFilter = AssetFilter.STOCKS;
              marketRegionRebuildRequested = true;
              marketPage = 0;
            }
          }
        }
        workstationRebuildPending = nativeWorkstation && changed;
      }
      ui().render();
      return;
    }
    if (OPTION_REFRESH.equals(optionData)) {
      if (isProductQuoteVisible()) {
        productQuoteRefreshRequested = true;
        commodityBookRefreshRequested = true;
      }
      if (navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
        dividendRefreshRequested = true;
      }
      refreshEconomySnapshot(true);
      ui().render();
      return;
    }
    if (OPTION_TOGGLE_INSPECTOR.equals(optionData)) {
      workstationInspectorOpen = !workstationInspectorOpen;
      workstationRebuildPending = nativeWorkstation;
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String && ((String) optionData).startsWith(OPTION_TEST_PREFIX)) {
      String actionId = ((String) optionData).substring(OPTION_TEST_PREFIX.length());
      Optional<String> result = testTools.execute(actionId);
      if (result.isPresent()) {
        setFeedback(result.get(), false);
      } else {
        setFeedback(label("sxb.ui.test.action_failed", "Test action could not be executed."), true);
      }
      ui().render();
      return;
    }
    if (OPTION_BUY_ONE.equals(optionData)) {
      submitTicket(
          CashOrderTicketFactoryV1.TicketType.MARKET_BUY,
          normalizeQuickQuantity(tradingSettings.primaryOrderQuantity()));
      return;
    }
    if (OPTION_BUY_TEN.equals(optionData)) {
      submitTicket(
          CashOrderTicketFactoryV1.TicketType.MARKET_BUY,
          normalizeQuickQuantity(tradingSettings.secondaryOrderQuantity()));
      return;
    }
    if (OPTION_SELL_ONE.equals(optionData)) {
      submitTicket(
          CashOrderTicketFactoryV1.TicketType.MARKET_SELL,
          normalizeQuickQuantity(tradingSettings.primaryOrderQuantity()));
      return;
    }
    if (OPTION_SELL_TEN.equals(optionData)) {
      submitTicket(
          CashOrderTicketFactoryV1.TicketType.MARKET_SELL,
          normalizeQuickQuantity(tradingSettings.secondaryOrderQuantity()));
      return;
    }
    if (OPTION_LIMIT_BUY_ONE.equals(optionData)) {
      submitTicket(
          CashOrderTicketFactoryV1.TicketType.LIMIT_BUY,
          normalizeQuickQuantity(tradingSettings.primaryOrderQuantity()));
      return;
    }
    if (OPTION_LIMIT_SELL_ONE.equals(optionData)) {
      submitTicket(
          CashOrderTicketFactoryV1.TicketType.LIMIT_SELL,
          normalizeQuickQuantity(tradingSettings.primaryOrderQuantity()));
      return;
    }
    if (OPTION_STOP_SELL_ONE.equals(optionData)) {
      submitTicket(
          CashOrderTicketFactoryV1.TicketType.STOP_SELL,
          normalizeQuickQuantity(tradingSettings.primaryOrderQuantity()));
      return;
    }
    if (OPTION_CUSTOM_MARKET_BUY.equals(optionData)) {
      ui().openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType.MARKET_BUY);
      return;
    }
    if (OPTION_CUSTOM_MARKET_SELL.equals(optionData)) {
      ui().openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType.MARKET_SELL);
      return;
    }
    if (OPTION_CUSTOM_LIMIT_BUY.equals(optionData)) {
      ui().openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType.LIMIT_BUY);
      return;
    }
    if (OPTION_CUSTOM_LIMIT_SELL.equals(optionData)) {
      ui().openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType.LIMIT_SELL);
      return;
    }
    if (OPTION_CUSTOM_STOP_SELL.equals(optionData)) {
      ui().openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType.STOP_SELL);
      return;
    }
    if (OPTION_DEPOSIT_ONE_THOUSAND.equals(optionData)) {
      depositCredits(tradingSettings.walletDepositCredits());
      return;
    }
    if (OPTION_WITHDRAW_ONE_THOUSAND.equals(optionData)) {
      withdrawCredits(tradingSettings.walletWithdrawalCredits());
      return;
    }
    if (OPTION_CUSTOM_DEPOSIT.equals(optionData)) {
      ui().openCustomCreditsDialog(true);
      return;
    }
    if (OPTION_CUSTOM_WITHDRAW.equals(optionData)) {
      ui().openCustomCreditsDialog(false);
      return;
    }
    if (OPTION_INLINE_DEPOSIT.equals(optionData)) {
      submitInlineWalletTransfer(true);
      return;
    }
    if (OPTION_INLINE_WITHDRAW.equals(optionData)) {
      submitInlineWalletTransfer(false);
      return;
    }
    if (OPTION_TOGGLE_TIME_IN_FORCE.equals(optionData)) {
      orderTimeInForce = orderTimeInForce == TimeInForce.GTC ? TimeInForce.DAY : TimeInForce.GTC;
      setFeedback(
          label("sxb.ui.order.duration_selected", "New orders use")
              + ": "
              + orderTimeInForceText(orderTimeInForce),
          false);
      ui().renderLocal();
      return;
    }
    if (OPTION_SELL_ALL_MARKET.equals(optionData)) {
      submitSellAll(CashOrderTicketFactoryV1.TicketType.MARKET_SELL);
      return;
    }
    if (OPTION_SELL_ALL_LIMIT.equals(optionData)) {
      submitSellAll(CashOrderTicketFactoryV1.TicketType.LIMIT_SELL);
      return;
    }
    if (OPTION_STOP_ALL.equals(optionData)) {
      submitSellAll(CashOrderTicketFactoryV1.TicketType.STOP_SELL);
      return;
    }
    if (OPTION_SETTLE_TERMINATION.equals(optionData)) {
      settleNpcTermination();
      return;
    }
    if (optionData instanceof String && ((String) optionData).startsWith(OPTION_CANCEL_PREFIX)) {
      cancelOrder(((String) optionData).substring(OPTION_CANCEL_PREFIX.length()));
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_SELECT_CATALOG_COMPANY_PREFIX)) {
      selectedCatalogCompanyId =
          ((String) optionData).substring(OPTION_SELECT_CATALOG_COMPANY_PREFIX.length());
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_SELECT_MARKET_PREFIX)) {
      selectedCommodityKey = null;
      selectInstrument(((String) optionData).substring(OPTION_SELECT_MARKET_PREFIX.length()));
      openCompactInspector();
      if (navigation.current() == WorkspaceId.MARKETS) {
        navigation = navigation.select(WorkspaceId.INSTRUMENT);
      }
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_SELECT_COMMODITY_PREFIX)) {
      selectedCommodityKey =
          ProductQuoteUiProvider.ProductQuoteKeyV1.fromOptionToken(
              ((String) optionData).substring(OPTION_SELECT_COMMODITY_PREFIX.length()));
      recordChartPeriodChange(PriceChartPeriodV1.DAY);
      chartPeriod = PriceChartPeriodV1.DAY;
      chartIndicator = PriceChartIndicatorV1.NONE;
      chartViewport = PriceChartViewportV1.initial(0);
      chartPriceViewport = PriceChartPriceViewportV1.initial();
      chartViewportPreset = null;
      clearChartHover();
      productQuoteRefreshRequested = true;
      commodityBookRefreshRequested = true;
      commodityPreview = Optional.empty();
      commodityActionMessage = null;
      if (navigation.current() == WorkspaceId.MARKETS) {
        navigation = navigation.select(WorkspaceId.INSTRUMENT);
      }
      ui().render();
      return;
    }
    if (OPTION_COMMODITY_QUANTITY_EDIT.equals(optionData)) {
      ui().openCommodityQuantityEditor();
      return;
    }
    if (OPTION_COMMODITY_PREVIEW_OPEN.equals(optionData)) {
      previewCommodityOpen();
      return;
    }
    if (OPTION_COMMODITY_PREVIEW_CLOSE.equals(optionData)) {
      previewCommodityClose();
      return;
    }
    if (OPTION_COMMODITY_CONFIRM.equals(optionData)) {
      confirmCommodityPreview();
      return;
    }
    if (OPTION_COMMODITY_CANCEL_DRAFT.equals(optionData)) {
      commodityPreview = Optional.empty();
      commodityActionMessage = null;
      commodityActionMessageError = false;
      ui().renderLocal();
      return;
    }
    if (OPTION_CLOSE.equals(optionData)) {
      ui().closeWorkstation();
      return;
    }
    logUiWarning("unhandled action=" + safeActionId(optionData), null);
    setFeedback(
        label("sxb.ui.action.unhandled", "This control is not connected in the current build."),
        true);
    ui().renderLocal();
  }

  String numericInputTitle() {
    switch (numericInputTarget) {
      case QUANTITY:
        return label("sxb.ui.input.quantity_title", "ORDER QUANTITY");
      case PRICE:
        return ticketMode == TicketMode.STOP
            ? label("sxb.ui.workstation.trigger_price", "TRIGGER PRICE")
            : label("sxb.ui.workstation.limit_price", "LIMIT PRICE");
      case EXIT_PLAN_PRICE:
        return label("sxb.ui.exit_plan.trigger", "EXIT TRIGGER PRICE");
      case EXIT_PLAN_PERCENT:
        return label("sxb.ui.exit_plan.return_percent", "PROFIT / LOSS PERCENT");
      case CREDITS_DEPOSIT:
        return label("sxb.ui.wallet.custom_deposit", "CUSTOM DEPOSIT");
      case CREDITS_WITHDRAW:
        return label("sxb.ui.wallet.custom_withdraw", "CUSTOM WITHDRAWAL");
      default:
        throw new AssertionError("unreachable numeric input target");
    }
  }

  /** 数量和信用点只接受整数；价格与收益率允许一个小数点。 */
  TextInputStateV1.ModeV1 numericInputMode() {
    switch (numericInputTarget) {
      case QUANTITY:
      case CREDITS_DEPOSIT:
      case CREDITS_WITHDRAW:
        return TextInputStateV1.ModeV1.POSITIVE_INTEGER;
      case PRICE:
      case EXIT_PLAN_PRICE:
      case EXIT_PLAN_PERCENT:
        return TextInputStateV1.ModeV1.POSITIVE_DECIMAL;
      default:
        throw new AssertionError("unreachable numeric input target");
    }
  }

  void numericInputTextChanged(String value) {
    numericInputDraft = value == null ? "" : value;
    numericInputError = null;
    ui().refreshNumericInputOverlay();
  }

  String numericInputPrompt() {
    switch (numericInputTarget) {
      case QUANTITY:
        return label("sxb.ui.input.quantity_prompt", "Type digits, then press Enter.");
      case PRICE:
        return label("sxb.ui.input.price_prompt", "Type a price, then press Enter.");
      case EXIT_PLAN_PRICE:
        return label(
            "sxb.ui.exit_plan.price_prompt", "Type a positive trigger price, then press Enter.");
      case EXIT_PLAN_PERCENT:
        return label(
            "sxb.ui.exit_plan.percent_prompt",
            "Type a positive position return percentage, then press Enter.");
      case CREDITS_DEPOSIT:
      case CREDITS_WITHDRAW:
        return label("sxb.ui.input.credits_prompt", "Enter a whole number of credits.");
      default:
        throw new AssertionError("unreachable numeric input target");
    }
  }

  void confirmNumericInput() {
    try {
      NumericInputTarget target = numericInputTarget;
      if (target == null) {
        return;
      }
      numericInputDraft = ui().currentNumericInputText(numericInputDraft);
      String adjustmentMessage = null;
      switch (target) {
        case QUANTITY:
          long requestedQuantity = PLAYER_NUMERIC_INPUT.parseQuantity(numericInputDraft);
          long quantity = clampTicketQuantityToAffordable(requestedQuantity);
          if (quantity != requestedQuantity) {
            adjustmentMessage =
                String.format(
                    Locale.ROOT,
                    label("sxb.ui.ticket.quantity_adjusted_to_max", "数量已按完整预占调整为最大可买 %d 股。"),
                    quantity);
          }
          if (!quantitySatisfiesTicketGrid(quantity)) {
            throw new IllegalArgumentException("quantity violates the ticket quantity grid");
          }
          orderQuantityDraft = Long.toString(quantity);
          break;
        case PRICE:
          orderPriceDraft = priceText(PLAYER_NUMERIC_INPUT.parsePrice(numericInputDraft));
          break;
        case EXIT_PLAN_PRICE:
          exitPlanPriceDraft = priceText(PLAYER_NUMERIC_INPUT.parsePrice(numericInputDraft));
          exitPlanError = null;
          break;
        case EXIT_PLAN_PERCENT:
          setExitPlanPercentBps(PLAYER_NUMERIC_INPUT.parsePercentBps(numericInputDraft));
          exitPlanError = null;
          break;
        case CREDITS_DEPOSIT:
          long depositAmount = PLAYER_NUMERIC_INPUT.parseCredits(numericInputDraft);
          finishNumericInput();
          depositCredits(depositAmount);
          return;
        case CREDITS_WITHDRAW:
          long withdrawalAmount = PLAYER_NUMERIC_INPUT.parseCredits(numericInputDraft);
          finishNumericInput();
          withdrawCredits(withdrawalAmount);
          return;
        default:
          throw new AssertionError("unreachable numeric input target");
      }
      finishNumericInput();
      if (adjustmentMessage == null) {
        feedback = null;
        feedbackError = false;
      } else {
        setFeedback(adjustmentMessage, false);
      }
      ui().render();
    } catch (IllegalArgumentException failure) {
      numericInputError =
          numericInputTarget == NumericInputTarget.QUANTITY
              ? quantityInputErrorMessage()
              : label(
                  "sxb.ui.input.invalid",
                  "The value is invalid. Check the amount, quantity, and decimal places.");
      ui().refreshNumericInputOverlay();
    }
  }

  void finishNumericInput() {
    ui().clearNumericInputView();
    numericInputTarget = null;
    numericInputDraft = "";
    numericInputError = null;
  }

  void cancelNumericInput() {
    ui().clearNumericInputView();
    numericInputTarget = null;
    numericInputDraft = "";
    numericInputError = null;
    ui().renderLocal();
  }

  /** 由玩家主动导出一份当前 committed 快照和最近 UI 日志。 */
  void exportDiagnostics() {
    uiRuntimeLog.flush();
    boolean written =
        TerminalUiDiagnosticBundle.export(
            campaignDiagnostics,
            runtimeSnapshot.orElse(null),
            safePersistenceStatus(),
            localization,
            snapshot.orElse(null),
            uiRuntimeLog.recentLines());
    logUiSummary("diagnosticsExport=" + (written ? "written" : "failed"));
    setFeedback(
        label(
            written ? "sxb.diagnostic.export.success" : "sxb.diagnostic.export.failed",
            written
                ? "Diagnostics were written to the common diagnostics folder."
                : "Diagnostics export failed; see the game log."),
        !written);
    ui().render();
  }

  /** 仅在市场日/日内 tick 目标变化或展示状态落后时请求一次时钟推进。 */
  boolean marketClockNeedsAdvance(long timestamp) {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      return false;
    }
    int ticksPerDay = 1;
    Optional<CommittedSnapshotV1> displayed = displaySnapshot();
    if (displayed.isPresent() && displayed.get().primaryMarket().isPresent()) {
      ticksPerDay = displayed.get().primary().dayState().ticksPerDay();
    }
    long targetDay = StarsectorCampaignTime.gameDay(Global.getSector().getClock());
    int targetTick =
        StarsectorCampaignTime.tickForCalendar(
            Global.getSector().getClock(), Math.max(1, ticksPerDay));
    boolean targetChanged = targetDay != lastMarketClockDay || targetTick != lastMarketClockTick;
    if (targetChanged) {
      lastMarketClockDay = targetDay;
      lastMarketClockTick = targetTick;
      return true;
    }
    if (!displayed.isPresent() || !displayed.get().primaryMarket().isPresent()) {
      return true;
    }
    FillStagedCommitMarketStateV1 current = displayed.get().primary();
    if (current.snapshot().dayId() < targetDay) {
      return true;
    }
    return current.snapshot().dayId() == targetDay && current.snapshot().tick() < targetTick;
  }

  /**
   * 在既有 250ms 刷新节拍内读取一次商品报价。
   *
   * <p>筛选、选择、刷新按钮和绘制事件只设置请求位；native owner-thread 调用只发生在这里，避免每个 UI 事件访问运行时。
   */
  boolean refreshProductQuotes(boolean force) {
    if (!productQuoteProvider.isPresent()) {
      return false;
    }
    if (!force && !productQuoteRefreshRequested && !isProductQuoteVisible()) {
      return false;
    }
    ProductQuoteUiProvider.ProductQuoteKeyV1 requestedKey =
        isCommodityDetailActive() ? selectedCommodityKey : null;
    long previousAuthoritySequence =
        productQuoteView
            .map(ProductQuoteUiProvider.ProductQuoteUiViewV1::authoritySequence)
            .orElse(-1L);
    ProductQuoteUiProvider.ProductQuoteUiViewV1 previousView = productQuoteView.orElse(null);
    String before = productQuoteFingerprint();
    Optional<ProductQuoteUiProvider.ProductQuoteUiViewV1> next =
        productQuoteProvider
            .get()
            .read(requestedKey, requestedKey == null ? 0 : PRODUCT_QUOTE_HISTORY_DAYS);
    productQuoteView = next;
    ProductQuoteUiProvider.ProductQuoteUiViewV1 nextView = next.orElse(null);
    if (nextView != previousView) {
      selectedCommodityQuoteView = null;
      selectedCommodityQuoteKey = null;
      selectedCommodityQuoteValue = null;
      selectedCommodityQuoteResolved = false;
      commodityLegendView = null;
      commodityLegendTextCache = null;
    }
    productQuoteReadError =
        next.isPresent()
            ? null
            : productLabel(
                "sxb.ui.commodity.read_unavailable",
                "No committed commodity quote view is available.",
                "当前没有已提交商品报价视图。");
    productQuoteRefreshRequested = false;
    commodityBookRefreshRequested = true;
    if (commodityPreview.isPresent()
        && (!next.isPresent() || next.get().authoritySequence() != previousAuthoritySequence)) {
      commodityPreview = Optional.empty();
      commodityActionMessage =
          productLabel(
              "sxb.ui.commodity.preview_stale",
              "The committed commodity state changed. Review the action again.",
              "已提交商品状态发生变化，请重新复核操作。");
      commodityActionMessageError = true;
    }
    if (next.isPresent() && requestedKey != null && !containsCommodity(next.get(), requestedKey)) {
      selectedCommodityKey = null;
      productQuoteView = Optional.empty();
      commodityPreview = Optional.empty();
      productQuoteReadError =
          productLabel(
              "sxb.ui.commodity.selection_missing",
              "The selected commodity is no longer present in the committed quote view.",
              "已选商品不在当前已提交报价视图中。");
    }
    productQuoteViewHistoryKey = productQuoteView.isPresent() ? requestedKey : null;
    return !Objects.equals(before, productQuoteFingerprint());
  }

  /** 在既有刷新节拍内读取选中商品的 book；空 book 是合法状态，不伪造持仓。 */
  boolean refreshCommodityBook(boolean force) {
    if (!isCommodityDetailActive()) {
      commodityBook = Optional.empty();
      commodityBookIdentity = null;
      commodityBookAuthoritySequence = -1L;
      commodityBookReadError = null;
      commodityBookRefreshRequested = false;
      return false;
    }
    long sequence =
        productQuoteView
            .map(ProductQuoteUiProvider.ProductQuoteUiViewV1::authoritySequence)
            .orElse(-1L);
    String identity = selectedCommodityKey.identity();
    if (!force
        && !commodityBookRefreshRequested
        && identity.equals(commodityBookIdentity)
        && sequence == commodityBookAuthoritySequence) {
      return false;
    }
    long previousBookSequence =
        commodityBook.map(value -> value.observation().sequence()).orElse(-1L);
    Optional<LiveRuntimeDomainAdapterV1.CommodityBookViewV1> next =
        commandProvider.readCommodityBook(StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID, null);
    if (commodityPreview.isPresent()
        && commodityPreviewClose
        && next.isPresent()
        && next.get().observation().sequence() != previousBookSequence) {
      commodityPreview = Optional.empty();
      commodityActionMessage =
          productLabel(
              "sxb.ui.commodity.preview_stale",
              "The committed commodity state changed. Review the action again.",
              "已提交商品状态发生变化，请重新复核操作。");
      commodityActionMessageError = true;
    }
    commodityBook = next;
    commodityBookIdentity = identity;
    commodityBookAuthoritySequence = sequence;
    commodityBookReadError =
        next.isPresent()
            ? null
            : productLabel(
                "sxb.ui.commodity.book_unavailable",
                "No committed commodity book is available.",
                "当前没有已提交的商品持仓视图。");
    commodityBookRefreshRequested = false;
    return true;
  }

  void previewCommodityOpen() {
    if (commodityCommandInFlight) {
      return;
    }
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = selectedCommodityQuote();
    if (!selected.isPresent()) {
      setCommodityFeedback(
          productLabel(
              "sxb.ui.commodity.select_required",
              "Select a commodity before opening a position.",
              "请先选择商品再开仓。"),
          true);
      return;
    }
    long quantity = commodityQuantityOrZero();
    if (quantity <= 0L) {
      setCommodityFeedback(
          productLabel(
              "sxb.ui.commodity.invalid_quantity",
              "Enter a positive whole-number commodity quantity.",
              "请输入正整数商品数量。"),
          true);
      return;
    }
    commodityCommandInFlight = true;
    try {
      Optional<LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1> preview =
          commandProvider.previewCommodityOpen(
              selected.get().sourceModId(), selected.get().commodityId(), quantity);
      commodityPreview = preview;
      commodityPreviewClose = false;
      if (preview.isPresent()) {
        setCommodityFeedback(
            productLabel(
                "sxb.ui.commodity.preview_open_ready",
                "Review the LONG open preview, then confirm.",
                "请复核商品多头开仓预览后确认。"),
            false);
      } else {
        setCommodityFeedback(
            productLabel(
                "sxb.ui.commodity.preview_unavailable",
                "The commodity preview is unavailable. No order was submitted.",
                "商品预览不可用，未提交订单。"),
            true);
      }
    } catch (RuntimeException | LinkageError failure) {
      commodityPreview = Optional.empty();
      setCommodityFeedback(
          productLabel(
              "sxb.ui.commodity.preview_failed",
              "The commodity preview failed closed.",
              "商品预览失败并已关闭。"),
          true);
      logUiWarning("commodity open preview failed", failure);
    } finally {
      commodityCommandInFlight = false;
    }
    ui().render();
  }

  void previewCommodityClose() {
    if (commodityCommandInFlight) {
      return;
    }
    Optional<LiveRuntimeDomainAdapterV1.CommodityBookPositionV1> position =
        selectedCommodityPosition();
    if (!position.isPresent() || selectedCommodityKey == null) {
      setCommodityFeedback(
          productLabel(
              "sxb.ui.commodity.no_position",
              "No committed LONG commodity position is available to close.",
              "当前没有可平仓的商品多头持仓。"),
          true);
      return;
    }
    long quantity = commodityQuantityOrZero();
    if (quantity <= 0L || quantity > position.get().quantity().units()) {
      setCommodityFeedback(
          productLabel(
              "sxb.ui.commodity.invalid_close_quantity",
              "The close quantity must be positive and no larger than the position.",
              "平仓数量必须为正且不能超过当前持仓。"),
          true);
      return;
    }
    commodityCommandInFlight = true;
    try {
      Optional<LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1> preview =
          commandProvider.previewCommodityClose(
              position.get().contract().contractInstrumentId(), quantity);
      commodityPreview = preview;
      commodityPreviewClose = true;
      if (preview.isPresent()) {
        setCommodityFeedback(
            productLabel(
                "sxb.ui.commodity.preview_close_ready",
                "Review the FIFO LONG close preview, then confirm.",
                "请复核商品多头 FIFO 平仓预览后确认。"),
            false);
      } else {
        setCommodityFeedback(
            productLabel(
                "sxb.ui.commodity.preview_unavailable",
                "The commodity preview is unavailable. No order was submitted.",
                "商品预览不可用，未提交订单。"),
            true);
      }
    } catch (RuntimeException | LinkageError failure) {
      commodityPreview = Optional.empty();
      setCommodityFeedback(
          productLabel(
              "sxb.ui.commodity.preview_failed",
              "The commodity preview failed closed.",
              "商品预览失败并已关闭。"),
          true);
      logUiWarning("commodity close preview failed", failure);
    } finally {
      commodityCommandInFlight = false;
    }
    ui().render();
  }

  void confirmCommodityPreview() {
    if (commodityCommandInFlight) {
      return;
    }
    Optional<LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1> preview = commodityPreview;
    if (!preview.isPresent()) {
      setCommodityFeedback(
          productLabel(
              "sxb.ui.commodity.confirm_without_preview",
              "Review a commodity action before confirming.",
              "请先复核商品操作再确认。"),
          true);
      return;
    }
    LiveRuntimeDomainAdapterV1.CommodityTradePreviewV1 checked = preview.get();
    if (!commodityPreviewClose && selectedCommodityKey == null) {
      setCommodityFeedback(
          productLabel(
              "sxb.ui.commodity.select_required",
              "Select a commodity before opening a position.",
              "请先选择商品再开仓。"),
          true);
      return;
    }
    String requestId =
        "sxb-commodity-" + (commodityPreviewClose ? "close" : "open") + "-" + UUID.randomUUID();
    commodityCommandInFlight = true;
    try {
      Optional<LiveRuntimeDomainAdapterV1.CommodityTradeResultV1> result =
          commodityPreviewClose
              ? commandProvider.closeCommodityPosition(
                  requestId, checked.contract().contractInstrumentId(), checked.quantity().units())
              : commandProvider.openCommodityPosition(
                  requestId,
                  selectedCommodityKey.sourceModId(),
                  selectedCommodityKey.commodityId(),
                  checked.quantity().units());
      commodityPreview = Optional.empty();
      commodityBookRefreshRequested = true;
      productQuoteRefreshRequested = true;
      if (result.isPresent()) {
        setCommodityFeedback(
            productLabel(
                "sxb.ui.commodity.confirmed",
                "The commodity action was committed by Rust.",
                "Rust 已提交商品操作。"),
            false);
      } else {
        setCommodityFeedback(
            productLabel(
                "sxb.ui.commodity.confirm_failed",
                "The commodity action was rejected or the authority failed closed.",
                "商品操作被拒绝或交易权威已关闭。"),
            true);
      }
    } catch (RuntimeException | LinkageError failure) {
      commodityPreview = Optional.empty();
      setCommodityFeedback(
          productLabel(
              "sxb.ui.commodity.confirm_failed",
              "The commodity action was rejected or the authority failed closed.",
              "商品操作被拒绝或交易权威已关闭。"),
          true);
      logUiWarning("commodity action failed", failure);
    } finally {
      commodityCommandInFlight = false;
    }
    ui().render();
  }

  void setCommodityFeedback(String message, boolean error) {
    commodityActionMessage = message;
    commodityActionMessageError = error;
    if (error) {
      setFeedback(message, true);
    }
  }

  /** 在既有刷新节拍内读取一次 NPC 分红视图，点击事件只设置请求位。 */
  boolean refreshDividendView(boolean force) {
    if (!dividendUiProvider.isPresent()) {
      return false;
    }
    if (!force && !dividendRefreshRequested && !isDividendWorkspaceActive()) {
      return false;
    }
    String before = dividendUiFingerprint();
    if (stockOnlyProductScope) {
      dividendProjection = Optional.empty();
      dividendReadError =
          productLabel(
              "sxb.ui.dividend.auto.note",
              "Each month, 0.10 percent of committed closing position value is paid automatically "
                  + "in the game's monthly report.",
              "每月按已提交持仓与收盘价的 0.10％ 自动计入原版月度报告。");
      dividendRefreshRequested = false;
      pendingDividendClaimId = null;
      return !before.equals(dividendUiFingerprint());
    }
    Set<String> quotedInstrumentIds = new TreeSet<String>();
    if (displaySnapshot().isPresent()) {
      quotedInstrumentIds.addAll(displaySnapshot().get().markets().keySet());
    }
    Optional<DividendUiProvider.DividendUiViewV1> next =
        dividendUiProvider
            .get()
            .read(
                StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
                quotedInstrumentIds,
                testTools.activeScenarioSummary().orElse(null));
    dividendProjection = Optional.of(DividendUiPresenterV1.project(next, null));
    dividendReadError =
        next.isPresent()
            ? null
            : productLabel(
                "sxb.ui.dividend.empty.no_runtime",
                "No dividend runtime is active.",
                "当前没有运行中的分红系统。");
    dividendRefreshRequested = false;
    if (pendingDividendClaimId != null
        && !dividendPaymentView(pendingDividendClaimId).isPresent()) {
      pendingDividendClaimId = null;
      dividendActionMessage =
          productLabel(
              "sxb.ui.dividend.reason.not_pay_day", "Waiting for the payment day.", "等待支付日。");
      dividendActionMessageError = true;
    }
    return !before.equals(dividendUiFingerprint());
  }

  void selectDividendPayment(String claimId) {
    if (!dividendPaymentView(claimId).isPresent()) {
      setFeedback(
          productLabel(
              "sxb.ui.dividend.reason.not_pay_day", "Waiting for the payment day.", "等待支付日。"),
          true);
      ui().render();
      return;
    }
    pendingDividendClaimId = claimId;
    dividendActionMessage = null;
    dividendActionMessageError = false;
    ui().renderLocal();
  }

  void confirmDividendPayment() {
    if (pendingDividendClaimId == null) {
      setFeedback(
          productLabel(
              "sxb.ui.dividend.reason.not_pay_day", "Waiting for the payment day.", "等待支付日。"),
          true);
      ui().render();
      return;
    }
    if (!dividendCommandPort.isPresent()
        || !dividendPaymentView(pendingDividendClaimId).isPresent()) {
      pendingDividendClaimId = null;
      dividendActionMessage =
          productLabel(
              "sxb.ui.dividend.reason.not_pay_day", "Waiting for the payment day.", "等待支付日。");
      dividendActionMessageError = true;
      ui().render();
      return;
    }
    String claimId = pendingDividendClaimId;
    DividendPaymentUiCommandPort.DividendPaymentUiResultV1 result;
    try {
      result = dividendCommandPort.get().settle(claimId);
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("dividend payment failed", failure);
      result =
          DividendPaymentUiCommandPort.DividendPaymentUiResultV1.rejected(
              claimId, "DIVIDEND_SETTLE_FAILED");
    }
    pendingDividendClaimId = null;
    if (result.ledgerConfirmed()) {
      dividendActionMessage =
          (result.status() == DividendPaymentUiCommandPort.StatusV1.REPLAYED
                  ? productLabel(
                      "sxb.ui.dividend.payment_replayed",
                      "Dividend payment safely replayed.",
                      "分红支付已安全重放。")
                  : productLabel(
                      "sxb.ui.dividend.payment_committed",
                      "Dividend payment committed.",
                      "分红支付已提交。"))
              + " "
              + money(result.paymentAmountMinorUnits());
      dividendActionMessageError = false;
      dividendRefreshRequested = true;
    } else {
      dividendActionMessage = dividendRejectedText(result.reasonCode());
      dividendActionMessageError = true;
    }
    ui().render();
  }

  void toggleCampaignPause() {
    if (Global.getSector() == null) {
      return;
    }
    captureCampaignTimeState();
    if (campaignPauseIntent == null) {
      return;
    }
    boolean paused = campaignPauseIntent.toggle();
    Global.getSector().setPaused(paused);
    refreshEconomySnapshot(true);
    ui().render();
    logUiSummary("campaignTime=" + (paused ? "paused" : "resumed"));
  }

  void captureCampaignTimeState() {
    if (campaignPauseIntent != null || Global.getSector() == null) {
      return;
    }
    campaignPauseIntent = new CampaignPauseIntentV1(Global.getSector().isPaused());
  }

  void refreshEconomySnapshot(boolean force) {
    if (!economySnapshotVisible()) {
      return;
    }
    long now = System.nanoTime();
    if (!force && now - lastEconomySnapshotRefreshNanos < ECONOMY_SNAPSHOT_REFRESH_INTERVAL_NANOS) {
      return;
    }
    snapshot = snapshotProvider.read();
    lastEconomySnapshotRefreshNanos = now;
  }

  void openCompactInspector() {
    if (!workstationInspectorOpen) {
      workstationInspectorOpen = true;
      workstationRebuildPending = nativeWorkstation;
    }
  }

  void selectCompanyListKey(String key) {
    if (key.startsWith("instrument:")) {
      selectInstrument(key.substring("instrument:".length()));
      return;
    }
    if (key.startsWith("catalog:")) {
      selectedCatalogCompanyId = key.substring("catalog:".length());
    }
  }

  void cycleCompanyFactionFilter() {
    if (!displaySnapshot().isPresent()) {
      return;
    }
    companyFactionFilterId =
        nextFilterValue(companyFactionFilterId, companyFactionFilterIds(displaySnapshot().get()));
    companyListPage = 0;
    if (ui().refreshCompanyRailContentInPlace()) {
      return;
    }
    marketRegionRebuildRequested = true;
    ui().renderLocal();
  }

  void cycleCompanyIndustryFilter() {
    if (!displaySnapshot().isPresent()) {
      return;
    }
    companyIndustryFilterId =
        nextFilterValue(companyIndustryFilterId, companyIndustryFilterIds(displaySnapshot().get()));
    companyListPage = 0;
    if (ui().refreshCompanyRailContentInPlace()) {
      return;
    }
    marketRegionRebuildRequested = true;
    ui().renderLocal();
  }

  void cycleCompanyStatusFilter() {
    if (companyStatusFilter == null) {
      companyStatusFilter = InstrumentLifecycle.ACTIVE;
    } else {
      switch (companyStatusFilter) {
        case ACTIVE:
          companyStatusFilter = InstrumentLifecycle.SUSPENDED;
          break;
        case SUSPENDED:
          companyStatusFilter = InstrumentLifecycle.DELIST_PENDING;
          break;
        case DELIST_PENDING:
          companyStatusFilter = InstrumentLifecycle.SETTLED;
          break;
        case SETTLED:
        default:
          companyStatusFilter = null;
          break;
      }
    }
    companyListPage = 0;
    if (ui().refreshCompanyRailContentInPlace()) {
      return;
    }
    marketRegionRebuildRequested = true;
    ui().renderLocal();
  }

  /** 从战役持久内存恢复行情收益周期；非法值回退到周。 */
  MarketPerformancePeriodV1 loadMarketPerformancePeriodPreference() {
    try {
      if (Global.getSector() == null) {
        return MarketPerformancePeriodV1.WEEK;
      }
      MemoryAPI memory = Global.getSector().getMemoryWithoutUpdate();
      if (memory == null || !memory.contains(MARKET_PERIOD_MEMORY_KEY)) {
        return MarketPerformancePeriodV1.WEEK;
      }
      String raw = memory.getString(MARKET_PERIOD_MEMORY_KEY);
      return raw == null || raw.isEmpty()
          ? MarketPerformancePeriodV1.WEEK
          : MarketPerformancePeriodV1.valueOf(raw);
    } catch (RuntimeException | LinkageError failure) {
      logUiDetailed("marketPeriodPreferenceLoadFailed=" + failure.getClass().getSimpleName());
      return MarketPerformancePeriodV1.WEEK;
    }
  }

  void saveMarketPerformancePeriodPreference() {
    try {
      if (Global.getSector() == null) {
        return;
      }
      MemoryAPI memory = Global.getSector().getMemoryWithoutUpdate();
      if (memory != null) {
        memory.set(MARKET_PERIOD_MEMORY_KEY, marketPerformancePeriod.name());
      }
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("market period preference save failed", failure);
    }
  }

  /** 从战役持久内存恢复玩家自选；空字符串表示玩家主动清空，不能再次自动填充。 */
  boolean loadWatchlistPreference() {
    try {
      if (Global.getSector() == null) {
        return false;
      }
      MemoryAPI memory = Global.getSector().getMemoryWithoutUpdate();
      if (memory == null || !memory.contains(WATCHLIST_MEMORY_KEY)) {
        return false;
      }
      String raw = memory.getString(WATCHLIST_MEMORY_KEY);
      if (raw == null || raw.isEmpty()) {
        return true;
      }
      watchlistInstrumentIds.addAll(decodeWatchlistPreference(raw));
      return true;
    } catch (RuntimeException | LinkageError failure) {
      logUiDetailed("watchlistPreferenceLoadFailed=" + failure.getClass().getSimpleName());
      return false;
    }
  }

  void saveWatchlistPreference() {
    try {
      if (Global.getSector() == null) {
        return;
      }
      MemoryAPI memory = Global.getSector().getMemoryWithoutUpdate();
      if (memory == null) {
        return;
      }
      memory.set(WATCHLIST_MEMORY_KEY, encodeWatchlistPreference(watchlistInstrumentIds));
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("watchlist preference save failed", failure);
    }
  }

  void toggleSelectedWatchlistInstrument() {
    if (isCommodityWorkspaceActive()) {
      setFeedback(
          productLabel(
              "sxb.ui.commodity.watchlist_unavailable",
              "Commodity contracts are not part of the equity watchlist.",
              "商品合约不属于股票自选列表。"),
          true);
      ui().render();
      return;
    }
    if (selectedInstrumentId == null) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      ui().render();
      return;
    }
    toggleWatchlistInstrument(selectedInstrumentId);
  }

  void toggleWatchlistInstrument(String instrumentId) {
    if (instrumentId == null || instrumentId.isEmpty()) {
      return;
    }
    watchlistInitialized = true;
    if (!watchlistInstrumentIds.remove(instrumentId)) {
      watchlistInstrumentIds.add(instrumentId);
    }
    saveWatchlistPreference();
    marketRegionRebuildRequested = true;
    workstationRebuildPending = nativeWorkstation;
  }

  void cycleMarketPerformancePeriod() {
    MarketPerformancePeriodV1 requested = marketPerformancePeriod.next();
    if (requested == marketPerformancePeriod) {
      return;
    }
    marketPerformancePeriod = requested;
    marketPage = 0;
    marketScreenerPage = 0;
    marketRegionRebuildRequested = true;
    periodReturnCachePeriod = null;
    periodReturnCacheRuntime = null;
    periodReturnCacheDay = Long.MIN_VALUE;
    periodReturnSummaries = Collections.emptyMap();
    saveMarketPerformancePeriodPreference();
    ui().renderLocal();
  }

  void recordChartPeriodChange(PriceChartPeriodV1 next) {
    if (next != null && chartPeriod != null && next != chartPeriod) {
      chartPeriodSlideFrom = chartPeriod;
      chartPeriodSlideStartNanos = System.nanoTime();
    }
  }

  void applyChartViewportPreset(String presetId) {
    PriceChartViewportV1 next = PriceChartViewportV1.initial(0);
    Optional<CommittedSnapshotV1> displayed = displaySnapshot();
    if (displayed.isPresent()) {
      CommittedSnapshotV1 current = displayed.get();
      ensureSelectedMarket(current);
      Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(current);
      if (selected.isPresent()) {
        String instrumentId = selected.get().snapshot().instrumentId();
        next =
            PriceChartViewportPresetV1.resolve(
                projectedChartCandles(current, instrumentId), chartRangeForOption(presetId));
      }
    }
    chartViewport = next;
    chartPriceViewport = PriceChartPriceViewportV1.initial();
    chartViewportPreset = presetId;
    clearChartHover();
    ui().rebuildChartRegion();
  }

  /**
   * 只在实际票据输入或已提交市场证据变化时请求一次保证金预览。
   *
   * <p>滑杆拖动过程不触发 JNI；松开后的区域重建才会进入该缓存检查。
   */
  void ensureMarginPreviewForTicket(
      CommittedSnapshotV1 current, FillStagedCommitMarketStateV1 market) {
    if (ticketFinancing != TicketFinancing.MARGIN_LONG
        || ticketSide != TicketSide.BUY
        || ticketMode == TicketMode.STOP) {
      ticketMarginPreview = null;
      ticketMarginPreviewKey = null;
      return;
    }
    MarginLeverageV1 effectiveLeverage = effectiveTicketMarginLeverage();
    long quantity;
    Price conditionalPrice = null;
    try {
      quantity = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
      if (ticketMode == TicketMode.LIMIT) {
        conditionalPrice = PLAYER_NUMERIC_INPUT.parsePrice(orderPriceDraft);
      }
    } catch (IllegalArgumentException failure) {
      ticketMarginPreview = null;
      ticketMarginPreviewKey = null;
      return;
    }
    String key =
        current.observation().generationId()
            + ":"
            + market.snapshot().dayId()
            + ":"
            + market.snapshot().tick()
            + ":"
            + market.snapshot().instrumentId()
            + ":"
            + ticketMode.name()
            + ":"
            + quantity
            + ":"
            + (conditionalPrice == null ? "-" : conditionalPrice.raw())
            + ":"
            + effectiveLeverage.halfUnits();
    if (key.equals(ticketMarginPreviewKey)) {
      return;
    }
    ticketMarginPreviewKey = key;
    ticketMarginPreview = null;
    try {
      OrderSubmissionCommandV1 command;
      if (ticketMode == TicketMode.MARKET) {
        command =
            CashOrderTicketFactoryV1.create(
                StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
                market.snapshot().instrumentId(),
                current.observation().generationId(),
                market.snapshot().tick(),
                market.snapshot().bid(),
                market.snapshot().ask(),
                CashOrderTicketFactoryV1.TicketType.MARKET_BUY,
                quantity,
                "sxb-ui-margin-preview",
                orderTimeInForce,
                tradingSettings,
                effectiveLeverage);
      } else {
        command =
            CashOrderTicketFactoryV1.createCustom(
                StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
                market.snapshot().instrumentId(),
                current.observation().generationId(),
                market.snapshot().tick(),
                CashOrderTicketFactoryV1.TicketType.LIMIT_BUY,
                quantity,
                conditionalPrice,
                null,
                orderTimeInForce,
                "sxb-ui-margin-preview",
                effectiveLeverage);
      }
      commandProvider
          .previewMarginLong(command)
          .flatMap(OrderPreviewV1::marginLong)
          .ifPresent(preview -> ticketMarginPreview = preview);
    } catch (RuntimeException failure) {
      logUiSummary("marginPreviewCache=failed reason=" + failure.getClass().getSimpleName());
    }
  }

  void applyDirectionColorConvention(
      TerminalDisplaySettingsV1 settings, TerminalLocalization localization) {
    String locale = localization == null ? "" : localization.requestedLocale();
    UiTheme.activateDirectionConvention(settings.directionColorConvention(), locale);
    UiTheme.Colors colors = UiTheme.defaults().colors();
    Color up = new Color(colors.positive(), true);
    Color down = new Color(colors.negative(), true);
    directionUp = up;
    directionDown = down;
    directionBuy = up;
    directionSell = down;
  }

  void ensureSelectedOrder(CommittedSnapshotV1 snapshot, List<OrderReadViewV1> filtered) {
    if (selectedOrderId != null) {
      for (OrderReadViewV1 view : filtered) {
        if (selectedOrderId.equals(view.order().orderId())) {
          return;
        }
      }
    }
    selectedOrderId = filtered.isEmpty() ? null : filtered.get(0).order().orderId();
  }

  void openNativeQuantityEditor() {
    ui().openNumericInput(NumericInputTarget.QUANTITY);
  }

  void openNativePriceEditor() {
    if (ticketMode == TicketMode.MARKET) {
      return;
    }
    ui().openNumericInput(NumericInputTarget.PRICE);
  }

  void submitCurrentTicket() {
    long quantity;
    try {
      quantity = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
    } catch (IllegalArgumentException failure) {
      setFeedback(
          label(
              "sxb.ui.input.invalid_quantity",
              "Enter a positive whole-number quantity within the supported range."),
          true);
      ui().render();
      return;
    }
    if (ticketMode == TicketMode.MARKET) {
      submitTicket(currentTicketType(), quantity, ticketFinancing);
      return;
    }
    Price conditionalPrice;
    try {
      conditionalPrice = PLAYER_NUMERIC_INPUT.parsePrice(orderPriceDraft);
    } catch (IllegalArgumentException failure) {
      setFeedback(
          label(
              "sxb.ui.input.invalid_price",
              "Enter a positive price with at most four decimal places."),
          true);
      ui().render();
      return;
    }
    submitCustomTicket(currentTicketType(), quantity, conditionalPrice, ticketFinancing);
  }

  /** 保证买入草稿使用整手，卖出允许任意正整数股。 */
  void ensureTicketQuantityLot(FillStagedCommitMarketStateV1 market) {
    long lotSize = Math.max(1L, market.snapshot().lotSizeUnits().units());
    long quantity;
    try {
      quantity = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
    } catch (IllegalArgumentException ignored) {
      quantity = 0L;
    }
    OrderTicketQuantityProjectionV1.ProjectionV1 projection =
        ORDER_TICKET_QUANTITY_PROJECTION.project(ticketOrderSide(), lotSize, quantity, null, null);
    if (projection.requestedQuantityValid()) {
      long clamped = clampTicketQuantityToAffordable(quantity);
      if (clamped != quantity) {
        orderQuantityDraft = Long.toString(clamped);
      }
      return;
    }
    orderQuantityDraft = Long.toString(projection.minimumQuantityUnits());
  }

  void adjustTicketQuantity(long delta) {
    long current;
    try {
      current = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
    } catch (IllegalArgumentException failure) {
      current = tradingSettings.primaryOrderQuantity();
    }
    long lotSize = Math.max(1L, activeLotSize());
    long step =
        ORDER_TICKET_QUANTITY_PROJECTION
            .project(ticketOrderSide(), lotSize, current, null, null)
            .quantityStepUnits();
    long adjusted;
    try {
      adjusted = Math.addExact(current, Math.multiplyExact(delta, step));
    } catch (ArithmeticException failure) {
      adjusted = delta < 0L ? 1L : TerminalTradingSettingsV1.MAX_ORDER_QUANTITY;
    }
    adjusted = Math.max(1L, Math.min(TerminalTradingSettingsV1.MAX_ORDER_QUANTITY, adjusted));
    adjusted = clampTicketQuantityToAffordable(adjusted);
    orderQuantityDraft = Long.toString(adjusted);
  }

  void adjustConditionalPrice(long steps) {
    if (ticketMode == TicketMode.MARKET || !runtimeSnapshot.isPresent()) {
      return;
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(runtimeSnapshot.get());
    if (!market.isPresent()) {
      return;
    }
    Price current;
    try {
      current = PLAYER_NUMERIC_INPUT.parsePrice(orderPriceDraft);
    } catch (IllegalArgumentException failure) {
      current = defaultConditionalPrice(market.get());
    }
    long adjusted;
    try {
      adjusted = Math.addExact(current.raw(), Math.multiplyExact(steps, 100L));
    } catch (ArithmeticException failure) {
      adjusted = steps < 0L ? 1L : Price.MAX_RAW;
    }
    adjusted = Math.max(1L, Math.min(Price.MAX_RAW, adjusted));
    orderPriceDraft = priceText(Price.ofRaw(adjusted));
  }

  /** 提交内联数量输入；成功时重建票据摘要，失败时回到上次有效值并显示原因。 */
  void commitInlineQuantity(String value, String fallback) {
    orderQuantityDraft = value == null ? "" : value.trim();
    try {
      long requested = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
      long quantity = clampTicketQuantityToAffordable(requested);
      if (!quantitySatisfiesTicketGrid(quantity)) {
        throw new IllegalArgumentException("quantity violates the ticket quantity grid");
      }
      orderQuantityDraft = Long.toString(quantity);
      if (quantity != requested) {
        setFeedback(
            String.format(
                Locale.ROOT,
                label("sxb.ui.ticket.quantity_adjusted_to_max", "数量已按完整预占调整为最大可买 %d 股。"),
                quantity),
            false);
      } else {
        feedback = null;
        feedbackError = false;
      }
    } catch (IllegalArgumentException failure) {
      orderQuantityDraft = fallback == null ? "" : fallback;
      setFeedback(quantityInputErrorMessage(), true);
    }
    ui().renderLocal();
  }

  /** 提交内联条件价输入；数值规范化后重新生成票据摘要。 */
  void commitInlinePrice(String value, String fallback) {
    orderPriceDraft = value == null ? "" : value.trim();
    try {
      orderPriceDraft = priceText(PLAYER_NUMERIC_INPUT.parsePrice(orderPriceDraft));
      feedback = null;
      feedbackError = false;
    } catch (IllegalArgumentException failure) {
      orderPriceDraft = fallback == null ? "" : fallback;
      setFeedback(
          label(
              "sxb.ui.input.invalid_price",
              "Enter a positive price with at most four decimal places."),
          true);
    }
    ui().renderLocal();
  }

  /** Esc 取消内联编辑时恢复进入编辑前的副本，不产生任何业务提交。 */
  void cancelInlineDraft(Runnable restore) {
    Objects.requireNonNull(restore, "restore").run();
    feedback = null;
    feedbackError = false;
    ui().renderLocal();
  }

  /** 将条件价直接对齐到同一 committed 市场的 clean mark，不接受 UI 生成的替代价格。 */
  void fillConditionalPriceToCurrentMark() {
    if (ticketMode == TicketMode.MARKET || !runtimeSnapshot.isPresent()) {
      return;
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(runtimeSnapshot.get());
    if (!market.isPresent()) {
      return;
    }
    orderPriceDraft = priceText(market.get().snapshot().cleanMark());
    ticketMarginPreview = null;
    ticketMarginPreviewKey = null;
  }

  void refreshCompanyCatalogMigrationPreview() {
    try {
      CompanyCatalogMigrationUiPort.PreviewV1 preview =
          companyCatalogMigrationPort.preview(localization.requestedLocale());
      companyCatalogMigrationPreview =
          preview == null ? unavailableCompanyCatalogMigrationPreviewView() : preview;
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("company catalog migration preview failed", failure);
      companyCatalogMigrationPreview = unavailableCompanyCatalogMigrationPreviewView();
    }
  }

  void openCompanyCatalogMigrationModal() {
    numericInputTarget = null;
    numericInputDraft = "";
    numericInputError = null;
    exitPlanModalOpen = false;
    exitPlanError = null;
    refreshCompanyCatalogMigrationPreview();
    companyCatalogMigrationResult = null;
    companyCatalogMigrationModalOpen = true;
    ui().renderLocal();
  }

  void refreshCompanyCatalogMigrationFromModal() {
    refreshCompanyCatalogMigrationPreview();
    companyCatalogMigrationResult = null;
    ui().renderLocal();
  }

  void closeCompanyCatalogMigrationModal() {
    if (!companyCatalogMigrationModalOpen) {
      return;
    }
    companyCatalogMigrationModalOpen = false;
    companyCatalogMigrationResult = null;
    ui().renderLocal();
  }

  void confirmCompanyCatalogMigration() {
    CompanyCatalogMigrationUiPort.PreviewV1 preview = companyCatalogMigrationPreview;
    if (preview == null
        || preview.state() != CompanyCatalogMigrationUiPort.StateV1.READY
        || preview.confirmationToken().isEmpty()) {
      companyCatalogMigrationResult =
          new CompanyCatalogMigrationUiPort.ResultV1(
              false, false, CompanyCatalogMigrationUiPort.FailureV1.NOT_PENDING, 0, 0);
      ui().renderLocal();
      return;
    }
    CompanyCatalogMigrationUiPort.ResultV1 result =
        companyCatalogMigrationPort.confirm(preview.confirmationToken());
    companyCatalogMigrationResult =
        result == null
            ? new CompanyCatalogMigrationUiPort.ResultV1(
                false, false, CompanyCatalogMigrationUiPort.FailureV1.UNAVAILABLE, 0, 0)
            : result;
    refreshCompanyCatalogMigrationPreview();
    String feedbackText =
        companyCatalogMigrationResult.applied()
            ? label(
                companyCatalogMigrationResult.runtimeReady()
                    ? "sxb.ui.company_migration.success_detail"
                    : "sxb.ui.company_migration.runtime_pending_detail",
                companyCatalogMigrationResult.runtimeReady()
                    ? "新存档代次已确认；现金、持仓、订单与历史按同一映射保留。"
                    : "新存档代次已确认；请重新打开终端或重新读档后再交易。")
            : companyCatalogMigrationFailureText(companyCatalogMigrationResult.failure());
    setFeedback(feedbackText, !companyCatalogMigrationResult.applied());
    ui().render();
  }

  void openExitPlanModal() {
    OptionalLong sellable = sellableQuantity(runtimeSnapshot);
    if (!sellable.isPresent() || sellable.getAsLong() <= 0L) {
      setFeedback(label("sxb.ui.position.exit_plan_requires_long", "该退出计划入口当前只适用于已有可卖多头仓位。"), true);
      ui().renderLocal();
      return;
    }
    numericInputTarget = null;
    exitPlanModalOpen = true;
    exitPlanMode = ExitPlanMode.TAKE_PROFIT;
    exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;
    exitPlanQuantityPercentage = POSITION_CLOSE_MAX_PERCENT;
    exitPlanTrailingDistanceBps = 500;
    exitPlanPercentDraft = "10";
    exitPlanPriceDraft = defaultExitPlanPriceText();
    exitPlanError = null;
    ui().renderLocal();
  }

  void closeExitPlanModal() {
    if (!exitPlanModalOpen) {
      return;
    }
    exitPlanModalOpen = false;
    exitPlanError = null;
    ui().renderLocal();
  }

  /** 提交退出计划内联数值；成功时规范化并刷新摘要，失败时保留错误提示和上次有效值。 */
  void commitExitPlanInlineDraft(boolean percentBasis, String value, String fallback) {
    try {
      String raw = value == null ? "" : value.trim();
      if (percentBasis) {
        setExitPlanPercentBps(PLAYER_NUMERIC_INPUT.parsePercentBps(raw));
      } else {
        exitPlanPriceDraft = priceText(PLAYER_NUMERIC_INPUT.parsePrice(raw));
      }
      exitPlanError = null;
    } catch (IllegalArgumentException failure) {
      if (percentBasis) {
        exitPlanPercentDraft = fallback == null ? "" : fallback;
      } else {
        exitPlanPriceDraft = fallback == null ? "" : fallback;
      }
      exitPlanError =
          percentBasis
              ? label(
                  "sxb.ui.input.invalid_price",
                  "Enter a positive price with at most four decimal places.")
              : label("sxb.ui.exit_plan.invalid_price", "Enter a valid trigger price.");
    }
    ui().renderLocal();
  }

  void setExitPlanPercentBps(int bps) {
    if (bps <= 0) {
      throw new IllegalArgumentException("exit-plan percent must be positive");
    }
    exitPlanPercentDraft =
        java.math.BigDecimal.valueOf(bps, 2).stripTrailingZeros().toPlainString();
    exitPlanPriceDraft = exitPlanPriceFromPercent(bps);
    exitPlanError = null;
  }

  void submitExitPlan() {
    Optional<CommittedOrderContext> context = committedOrderContext();
    OptionalLong sellable = sellableQuantity(runtimeSnapshot);
    OptionalLong mark = selectedCleanMarkRaw();
    if (!context.isPresent() || !sellable.isPresent() || !mark.isPresent()) {
      exitPlanError = label("sxb.ui.exit_plan.unavailable", "当前没有可验证的持仓或已提交行情。");
      ui().renderLocal();
      return;
    }
    Price trigger;
    try {
      if (exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT) {
        exitPlanPriceDraft =
            exitPlanPriceFromPercent(PLAYER_NUMERIC_INPUT.parsePercentBps(exitPlanPercentDraft));
        if (exitPlanPriceDraft.isEmpty()) {
          throw new IllegalArgumentException("percentage has no valid trigger price");
        }
      }
      trigger = PLAYER_NUMERIC_INPUT.parsePrice(exitPlanPriceDraft);
    } catch (IllegalArgumentException failure) {
      exitPlanError = label("sxb.ui.exit_plan.invalid_price", "请输入有效的触发价格。");
      ui().renderLocal();
      return;
    }
    if (exitPlanMode == ExitPlanMode.TAKE_PROFIT && trigger.raw() <= mark.getAsLong()) {
      exitPlanError = label("sxb.ui.exit_plan.tp_order", "止盈触发价必须高于当前标记价。");
      ui().renderLocal();
      return;
    }
    if (exitPlanMode == ExitPlanMode.STOP_LOSS && trigger.raw() >= mark.getAsLong()) {
      exitPlanError = label("sxb.ui.exit_plan.sl_order", "止损触发价必须低于当前标记价。");
      ui().renderLocal();
      return;
    }
    Optional<Price> liquidation = selectedEstimatedLiquidationPrice();
    if (exitPlanMode != ExitPlanMode.TAKE_PROFIT
        && liquidation.isPresent()
        && trigger.raw() <= liquidation.get().raw()) {
      exitPlanError =
          label("sxb.ui.exit_plan.sl_below_liquidation", "止损触发价必须高于估算强平价；当前杠杆会把该比例放大到强平线以下。");
      ui().renderLocal();
      return;
    }
    long quantity = closeQuantity(sellable.getAsLong(), exitPlanQuantityPercentage, 1L);
    if (quantity <= 0L) {
      exitPlanError = label("sxb.ui.exit_plan.no_quantity", "退出计划数量必须大于零。");
      ui().renderLocal();
      return;
    }
    CommittedOrderContext value = context.get();
    String suffix =
        nextCommandSuffix(
            "exit-plan-" + exitPlanMode.name().toLowerCase(Locale.ROOT) + "-" + quantity);
    String idempotencyKey = "sxb-ui-exit-plan-" + suffix;
    RateBps protection = tradingSettings.stopProtectionBps();
    OrderSubmissionCommandV1 command;
    if (exitPlanMode == ExitPlanMode.STOP_LOSS) {
      command =
          CashOrderTicketFactoryV1.createCustom(
              StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
              value.instrumentId,
              value.generationId,
              value.tick,
              CashOrderTicketFactoryV1.TicketType.STOP_SELL,
              quantity,
              trigger,
              protection,
              orderTimeInForce,
              idempotencyKey);
    } else {
      AdvancedOrderSpecV1 advanced =
          exitPlanMode == ExitPlanMode.TAKE_PROFIT
              ? AdvancedOrderSpecV1.takeProfit(null, null)
              : AdvancedOrderSpecV1.trailingStop(
                  new AdvancedOrderSpecV1.TrailingStopParameters(
                      trigger, RateBps.ofBps(exitPlanTrailingDistanceBps), RateBps.ofBps(5)),
                  null,
                  null);
      command =
          CashOrderTicketFactoryV1.createCustomWithAdvanced(
              StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
              value.instrumentId,
              value.generationId,
              value.tick,
              CashOrderTicketFactoryV1.TicketType.STOP_SELL,
              quantity,
              trigger,
              protection,
              orderTimeInForce,
              idempotencyKey,
              advanced);
    }
    exitPlanModalOpen = false;
    exitPlanError = null;
    submitCommand(command, suffix, TicketFinancing.CASH);
  }

  void preparePositionCloseDraft(int percentage) {
    Optional<CommittedSnapshotV1> current = runtimeSnapshot;
    if (percentage < POSITION_CLOSE_MIN_PERCENT
        || percentage > POSITION_CLOSE_MAX_PERCENT
        || !current.isPresent()
        || selectedInstrumentId == null
        || !selectedMarket(current.get()).isPresent()) {
      return;
    }
    positionClosePercentageDraft = percentage;
    OptionalLong longUnits = sellableQuantity(current);
    OptionalLong shortQuantity = shortUnits(current.get(), selectedInstrumentId);
    if (longUnits.isPresent() && longUnits.getAsLong() > 0L) {
      ticketSide = TicketSide.SELL;
      ticketFinancing = TicketFinancing.CASH;
      long quantity = closeQuantity(longUnits.getAsLong(), percentage, 1L);
      if (quantity <= 0L) {
        setFeedback(
            label("sxb.ui.position.no_close_quantity", "No position is available to close."), true);
        ui().renderLocal();
        return;
      }
      orderQuantityDraft = Long.toString(quantity);
    } else if (shortQuantity.isPresent() && shortQuantity.getAsLong() > 0L) {
      ticketSide = TicketSide.BUY;
      ticketFinancing = TicketFinancing.SHORT_CLOSE;
      long lot = Math.max(1L, activeLotSize());
      long quantity = closeQuantity(shortQuantity.getAsLong(), percentage, lot);
      if (quantity <= 0L) {
        setFeedback(
            label("sxb.ui.position.no_close_quantity", "No position is available to close."), true);
        ui().renderLocal();
        return;
      }
      orderQuantityDraft = Long.toString(quantity);
    } else {
      setFeedback(
          label("sxb.ui.position.no_close_quantity", "No position is available to close."), true);
      ui().renderLocal();
      return;
    }
    ticketMode = TicketMode.MARKET;
    ticketCloseMode = true;
    orderPriceDraft = "";
    ticketMarginPreview = null;
    ticketMarginPreviewKey = null;
    ui().renderLocal();
  }

  void fillTicketQuantityToPosition() {
    Optional<CommittedSnapshotV1> current = runtimeSnapshot;
    if (!current.isPresent()) {
      return;
    }
    if (ticketFinancing == TicketFinancing.SHORT_CLOSE) {
      OptionalLong shortUnits = shortUnits(current.get(), selectedInstrumentId);
      if (!shortUnits.isPresent() || shortUnits.getAsLong() <= 0L) {
        setFeedback(
            label(
                "sxb.ui.ticket.no_short_position",
                "There is no short position available to cover."),
            true);
        return;
      }
      orderQuantityDraft = Long.toString(shortUnits.getAsLong());
      return;
    }
    if (ticketSide == TicketSide.BUY) {
      Optional<FillStagedCommitMarketStateV1> market = selectedMarket(current.get());
      if (!market.isPresent()) {
        return;
      }
      if (ticketFinancing == TicketFinancing.MARGIN_LONG) {
        ensureMarginPreviewForTicket(current.get(), market.get());
        long maximum = marginMaximumBuyQuantity(current.get(), market.get());
        if (maximum <= 0L) {
          setFeedback(
              label(
                  "sxb.ui.ticket.insufficient_margin",
                  "Available margin cannot support a new long position."),
              true);
          return;
        }
        orderQuantityDraft = Long.toString(maximum);
        return;
      }
      long maximum = maximumAffordableCashBuyQuantity(current.get(), market.get());
      if (maximum <= 0L) {
        setFeedback(
            label("sxb.ui.ticket.insufficient_cash", "Insufficient free cash for this order."),
            true);
        return;
      }
      orderQuantityDraft = Long.toString(maximum);
      return;
    }
    OptionalLong sellable = sellableQuantity(current);
    if (!sellable.isPresent() || sellable.getAsLong() <= 0L) {
      setFeedback(
          label("sxb.ui.ticket.no_position", "There is no sellable position for this instrument."),
          true);
      return;
    }
    orderQuantityDraft = Long.toString(sellable.getAsLong());
  }

  long clampTicketQuantityToAffordable(long quantity) {
    if (quantity <= 0L
        || !runtimeSnapshot.isPresent()
        || ticketSide != TicketSide.BUY
        || ticketFinancing != TicketFinancing.CASH) {
      return quantity;
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(runtimeSnapshot.get());
    if (!market.isPresent()) {
      return quantity;
    }
    long maximum = maximumAffordableCashBuyQuantity(runtimeSnapshot.get(), market.get());
    return maximum > 0L ? Math.min(quantity, maximum) : quantity;
  }

  void submitTicket(CashOrderTicketFactoryV1.TicketType ticketType, long quantity) {
    submitTicket(ticketType, quantity, TicketFinancing.CASH);
  }

  void submitTicket(
      CashOrderTicketFactoryV1.TicketType ticketType, long quantity, TicketFinancing financing) {
    if (!validateTicketQuantity(quantity)) {
      return;
    }
    Optional<CommittedOrderContext> context = committedOrderContext();
    if (!context.isPresent()) {
      return;
    }
    CommittedOrderContext value = context.get();
    String suffix = nextCommandSuffix(ticketType.name().toLowerCase(Locale.ROOT) + "-" + quantity);
    boolean autoBatch =
        ticketAutoBatch && ticketType != CashOrderTicketFactoryV1.TicketType.STOP_SELL;
    if (rejectDuplicateAutoBatch(autoBatch, value.instrumentId)) {
      return;
    }
    TimeInForce effectiveTimeInForce = autoBatch ? TimeInForce.GTC : orderTimeInForce;
    MarginLeverageV1 commandLeverage =
        financing == TicketFinancing.MARGIN_LONG
            ? effectiveTicketMarginLeverage()
            : MarginLeverageV1.defaults();
    OrderSubmissionCommandV1 command =
        CashOrderTicketFactoryV1.create(
                StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
                value.instrumentId,
                value.generationId,
                value.tick,
                value.bid,
                value.ask,
                ticketType,
                quantity,
                "sxb-ui-order-" + suffix,
                effectiveTimeInForce,
                tradingSettings,
                commandLeverage)
            .withFillPolicy(
                autoBatch ? OrderFillPolicy.REMAINING_ACTIVE : OrderFillPolicy.PARTIAL_CANCEL);
    submitCommand(command, suffix, financing);
  }

  void submitCustomTicket(
      CashOrderTicketFactoryV1.TicketType ticketType, long quantity, Price conditionalPrice) {
    submitCustomTicket(ticketType, quantity, conditionalPrice, TicketFinancing.CASH);
  }

  void submitCustomTicket(
      CashOrderTicketFactoryV1.TicketType ticketType,
      long quantity,
      Price conditionalPrice,
      TicketFinancing financing) {
    if (!validateTicketQuantity(quantity)) {
      return;
    }
    Optional<CommittedOrderContext> context = committedOrderContext();
    if (!context.isPresent()) {
      return;
    }
    CommittedOrderContext value = context.get();
    String suffix = nextCommandSuffix(ticketType.name().toLowerCase(Locale.ROOT) + "-" + quantity);
    boolean autoBatch =
        ticketAutoBatch && ticketType != CashOrderTicketFactoryV1.TicketType.STOP_SELL;
    if (rejectDuplicateAutoBatch(autoBatch, value.instrumentId)) {
      return;
    }
    TimeInForce effectiveTimeInForce = autoBatch ? TimeInForce.GTC : orderTimeInForce;
    RateBps protection =
        ticketType == CashOrderTicketFactoryV1.TicketType.STOP_SELL
            ? tradingSettings.stopProtectionBps()
            : null;
    MarginLeverageV1 commandLeverage =
        financing == TicketFinancing.MARGIN_LONG
            ? effectiveTicketMarginLeverage()
            : MarginLeverageV1.defaults();
    OrderSubmissionCommandV1 command =
        CashOrderTicketFactoryV1.createCustom(
                StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
                value.instrumentId,
                value.generationId,
                value.tick,
                ticketType,
                quantity,
                conditionalPrice,
                protection,
                effectiveTimeInForce,
                "sxb-ui-order-" + suffix,
                commandLeverage)
            .withFillPolicy(
                autoBatch ? OrderFillPolicy.REMAINING_ACTIVE : OrderFillPolicy.PARTIAL_CANCEL);
    submitCommand(command, suffix, financing);
  }

  void submitCommand(OrderSubmissionCommandV1 command, String suffix, TicketFinancing financing) {
    if (!allowsEquityOrderActions()) {
      setFeedback(
          productLabel(
              "sxb.ui.commodity.order_blocked",
              "Equity orders cannot be submitted while the commodity view is active.",
              "商品视图激活时不能提交股票订单。"),
          true);
      ui().render();
      return;
    }
    if (financing == TicketFinancing.SHORT_OPEN && !tradingSettings.shortSellingEnabled()) {
      setFeedback(
          label("sxb.ui.ticket.short_disabled", "Short selling is disabled in the mod settings."),
          true);
      ui().render();
      return;
    }
    if (financing == TicketFinancing.SHORT_OPEN) {
      logUiDetailed(
          "orderPreview financing=SHORT_OPEN instrument="
              + command.instrumentId()
              + " type="
              + command.orderType().name()
              + " qty="
              + command.requestedQuantity().units());
      Optional<StockShortPreviewV1> shortPreview = commandProvider.previewOpenShort(command);
      if (!shortPreview.isPresent()) {
        setFeedback(
            label(
                "sxb.ui.order.runtime_unavailable",
                "The trading service is temporarily unavailable."),
            true);
        ui().render();
        return;
      }
      if (!shortPreview.get().canOpen()) {
        setFeedback(
            label(
                "sxb.ui.order.short_preview_rejected",
                "Short selling is unavailable now. Check borrow availability, margin, and price limits."),
            true);
        ui().render();
        return;
      }
      logUiSummary(
          "orderPreview=accepted type="
              + command.orderType().name()
              + " side="
              + command.side().name()
              + " financing="
              + financing.name());
      submitAcceptedCommand(command, suffix, financing);
      return;
    }
    // 命令携带玩家在已渲染快照中看到的代际、市场 tick 和身份；预览仅作提示，提交执行会再次权威校验。
    logUiDetailed(
        "orderPreview financing="
            + financing.name()
            + " instrument="
            + command.instrumentId()
            + " type="
            + command.orderType().name()
            + " qty="
            + command.requestedQuantity().units());
    Optional<OrderPreviewV1> preview =
        financing == TicketFinancing.MARGIN_LONG
            ? commandProvider.previewMarginLong(command)
            : financing == TicketFinancing.SHORT_CLOSE
                ? commandProvider.previewCloseShort(command)
                : commandProvider.preview(command);
    if (!preview.isPresent()) {
      setFeedback(
          label(
              "sxb.ui.order.runtime_unavailable",
              "The trading service is temporarily unavailable."),
          true);
      ui().render();
      return;
    }
    if (!preview.get().available()) {
      logUiSummary(
          "orderPreview=rejected reason="
              + preview.get().reasonCode().orElse(OrderReasonCode.INVALID_COMMAND).name());
      setFeedback(
          label("sxb.ui.order.preview_rejected", "Order rejected")
              + ": "
              + orderReasonText(preview.get().reasonCode().orElse(OrderReasonCode.INVALID_COMMAND)),
          true);
      ui().render();
      return;
    }
    logUiSummary(
        "orderPreview=accepted type="
            + command.orderType().name()
            + " side="
            + command.side().name()
            + " financing="
            + financing.name());
    submitAcceptedCommand(command, suffix, financing);
  }

  /** preview 已通过后立即提交同一命令；基础票据不再要求二次确认。 */
  void submitAcceptedCommand(
      OrderSubmissionCommandV1 command, String suffix, TicketFinancing financing) {
    Optional<OrderResultV1> result =
        financing == TicketFinancing.MARGIN_LONG
            ? commandProvider.submitMarginLong(command, "execute-" + suffix)
            : financing == TicketFinancing.SHORT_OPEN
                ? commandProvider.submitOpenShort(command, "execute-" + suffix)
                : financing == TicketFinancing.SHORT_CLOSE
                    ? commandProvider.submitCloseShort(command, "execute-" + suffix)
                    : commandProvider.submitAndExecute(command, "execute-" + suffix);
    if (!result.isPresent()) {
      logUiSummary("orderSubmit=runtime-unavailable");
      setFeedback(
          label(
              "sxb.ui.order.runtime_unavailable",
              "The trading service is temporarily unavailable."),
          true);
      ui().render();
      return;
    }
    logUiSummary(
        "orderSubmit="
            + result.get().status().name()
            + " reason="
            + result.get().reasonCode().map(Enum::name).orElse("none"));
    setFeedback(resultText(result.get()), isError(result.get()));
    ui().render();
  }

  void submitSellAll(CashOrderTicketFactoryV1.TicketType ticketType) {
    OptionalLong quantity = sellableQuantity(runtimeSnapshot);
    if (!quantity.isPresent()) {
      setFeedback(
          label("sxb.ui.order.no_sellable_position", "No sellable position is available."), true);
      ui().render();
      return;
    }
    submitTicket(ticketType, quantity.getAsLong());
  }

  void settleNpcTermination() {
    if (!synchronizeRuntimeClockForCommand()) {
      setClockAlignmentFeedback();
      return;
    }
    Optional<CommittedSnapshotV1> current = runtimeSnapshot;
    if (!current.isPresent() || !selectedMarket(current.get()).isPresent()) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      ui().render();
      return;
    }
    if (!terminationSettlementReady(current.get())) {
      setFeedback(
          label(
              "sxb.ui.company.settlement_not_ready",
              "Termination settlement prerequisites are no longer satisfied."),
          true);
      ui().render();
      return;
    }
    String instrumentId = selectedMarket(current.get()).get().snapshot().instrumentId();
    Optional<TerminationSettlementResultV1> result =
        commandProvider.settleNpcTermination(
            StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
            instrumentId,
            nextCommandSuffix("termination-settlement"));
    if (!result.isPresent()) {
      setFeedback(
          label(
              "sxb.ui.order.runtime_unavailable",
              "The trading service is temporarily unavailable."),
          true);
      ui().render();
      return;
    }
    setFeedback(terminationResultText(result.get()), terminationNeedsAttention(result.get()));
    ui().render();
  }

  /** 从账户票据的内联输入读取正整数信用点并提交对应钱包业务。 */
  void submitInlineWalletTransfer(boolean deposit) {
    String raw = deposit ? walletDepositDraft : walletWithdrawalDraft;
    long credits;
    try {
      credits = PLAYER_NUMERIC_INPUT.parseCredits(raw == null ? "" : raw.trim());
    } catch (IllegalArgumentException failure) {
      setFeedback(label("sxb.ui.input.credits_prompt", "Enter a whole number of credits."), true);
      ui().renderLocal();
      return;
    }
    if (deposit) {
      depositCredits(credits);
    } else {
      withdrawCredits(credits);
    }
  }

  void depositCredits(long credits) {
    WalletRecoverySnapshotV1 recovery = walletRecoverySnapshot();
    if (!recovery.normalWalletOperationsAllowed()) {
      setFeedback(walletRecoveryBlockedText(), true);
      ui().render();
      return;
    }
    String suffix = nextCommandSuffix("wallet-deposit-" + credits);
    logUiSummary("walletDeposit requestCredits=" + credits);
    logUiDetailed("walletDeposit commandId=" + "sxb-wallet-deposit-" + suffix);
    Optional<WalletShortTransactionResultV1> result =
        commandProvider.executeWalletTransaction(
            WalletShortTransactionModeV1.DEPOSIT, Money.ofCredits(credits), "sxb-" + suffix);
    if (!result.isPresent()) {
      logUiSummary("walletDeposit outcome=UNAVAILABLE");
      setFeedback(
          label(
              "sxb.ui.wallet.runtime_unavailable",
              "The wallet recovery service is temporarily unavailable."),
          true);
      ui().render();
      return;
    }
    logUiSummary(
        "walletDeposit outcome="
            + result.get().outcome().name()
            + " diagnostic="
            + (result.get().diagnosticCode() == null ? "none" : result.get().diagnosticCode()));
    setFeedback(walletResultText(result.get()), walletNeedsAttention(result.get()));
    ui().render();
  }

  void withdrawCredits(long credits) {
    WalletRecoverySnapshotV1 recovery = walletRecoverySnapshot();
    if (!recovery.normalWalletOperationsAllowed()) {
      setFeedback(walletRecoveryBlockedText(), true);
      ui().render();
      return;
    }
    String suffix = nextCommandSuffix("wallet-withdraw-" + credits);
    logUiSummary("walletWithdraw requestCredits=" + credits);
    logUiDetailed("walletWithdraw commandId=" + "sxb-wallet-withdraw-" + suffix);
    Optional<WalletShortTransactionResultV1> result =
        commandProvider.executeWalletTransaction(
            WalletShortTransactionModeV1.WITHDRAWAL, Money.ofCredits(credits), "sxb-" + suffix);
    if (!result.isPresent()) {
      logUiSummary("walletWithdraw outcome=UNAVAILABLE");
      setFeedback(
          label(
              "sxb.ui.wallet.runtime_unavailable",
              "The wallet recovery service is temporarily unavailable."),
          true);
      ui().render();
      return;
    }
    logUiSummary(
        "walletWithdraw outcome="
            + result.get().outcome().name()
            + " diagnostic="
            + (result.get().diagnosticCode() == null ? "none" : result.get().diagnosticCode()));
    setFeedback(walletResultText(result.get()), walletNeedsAttention(result.get()));
    ui().render();
  }

  void cancelOrder(String orderId) {
    if (!synchronizeRuntimeClockForCommand()) {
      setClockAlignmentFeedback();
      return;
    }
    Optional<CommittedSnapshotV1> current = runtimeSnapshot;
    if (!current.isPresent()) {
      logUiSummary("cancelOrder=unavailable order=" + orderId);
      setFeedback(
          label(
              "sxb.ui.order.runtime_unavailable",
              "The trading service is temporarily unavailable."),
          true);
      ui().render();
      return;
    }
    // 选项载荷保留完整订单 ID，但查询从已展示的已提交快照开始，使乐观期望版本与玩家选择撤单前实际看到的版本一致。
    Optional<OrderReadViewV1> target = Optional.empty();
    for (OrderReadViewV1 view : current.get().activeOrders()) {
      if (view.order().orderId().equals(orderId)) {
        target = Optional.of(view);
        break;
      }
    }
    if (!target.isPresent()) {
      logUiSummary("cancelOrder=not-found order=" + orderId);
      setFeedback(label("sxb.ui.order.not_found", "Order was not found."), true);
      ui().render();
      return;
    }
    Optional<FillStagedCommitMarketStateV1> targetMarket =
        marketForInstrument(current.get(), target.get().order().instrumentId());
    long tick = targetMarket.isPresent() ? targetMarket.get().snapshot().tick() : 0L;
    String suffix = nextCommandSuffix("cancel");
    OrderCancelCommandV1 command =
        new OrderCancelCommandV1(
            StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
            orderId,
            target.get().order().version(),
            OrderStatus.CANCELLED,
            OrderReasonCode.USER_CANCELLED,
            tick,
            current.get().observation().generationId(),
            "sxb-ui-cancel-" + suffix);
    logUiSummary(
        "cancelOrder=request order="
            + orderId
            + " expectedVersion="
            + target.get().order().version()
            + " tick="
            + tick);
    Optional<OrderResultV1> result = commandProvider.cancel(command);
    if (!result.isPresent()) {
      logUiSummary("cancelOrder=runtime-unavailable order=" + orderId);
      setFeedback(
          label(
              "sxb.ui.order.runtime_unavailable",
              "The trading service is temporarily unavailable."),
          true);
      ui().render();
      return;
    }
    logUiSummary(
        "cancelOrder=result order="
            + orderId
            + " status="
            + result.get().status().name()
            + " reason="
            + result.get().reasonCode().map(Enum::name).orElse("none"));
    setFeedback(resultText(result.get()), isError(result.get()));
    ui().render();
  }

  /** 一键清理当前标的历史重复智能单，解除重复的整笔资金预占。 */
  void cancelAutoBatchOrdersForSelectedInstrument() {
    if (!synchronizeRuntimeClockForCommand()) {
      setClockAlignmentFeedback();
      return;
    }
    if (!runtimeSnapshot.isPresent() || selectedInstrumentId == null) {
      setFeedback(
          label(
              "sxb.ui.order.runtime_unavailable",
              "The trading service is temporarily unavailable."),
          true);
      ui().render();
      return;
    }
    List<String> orderIds = new ArrayList<String>();
    for (OrderV2 order : activeAutoBatchOrders(runtimeSnapshot.get(), selectedInstrumentId)) {
      orderIds.add(order.orderId());
    }
    if (orderIds.isEmpty()) {
      setFeedback(label("sxb.ui.ticket.auto_batch_none", "该股票没有智能委托。"), true);
      ui().render();
      return;
    }
    int cancelled = 0;
    for (String orderId : orderIds) {
      cancelOrder(orderId);
      boolean stillActive =
          runtimeSnapshot.isPresent()
              && runtimeSnapshot.get().activeOrders().stream()
                  .anyMatch(view -> view.order().orderId().equals(orderId));
      if (!stillActive) {
        cancelled++;
      }
    }
    setFeedback(
        String.format(
            Locale.ROOT,
            label("sxb.ui.ticket.auto_batch_cancelled", "已撤销 %d/%d 笔智能委托。"),
            cancelled,
            orderIds.size()),
        cancelled != orderIds.size());
    ui().render();
  }
}
