/*
 * 职责：处理交易终端动作 ID、票据/钱包/公司/图表命令、模态草稿和 UI 刷新请求。
 * 边界：只把玩家意图转换为现有命令端口调用；校验、成交和持久化真值仍归 Rust。
 * 线程/生命周期：只由战役主线程上的 TradingTerminalSessionController 持有与释放。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import java.awt.Color;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.trading.OrderTicketQuantityProjectionV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.SessionPresenterProjectionV1;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.AdvancedOrderSpecV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.MarginLongPreviewV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;
import org.sectorbourse.diagnostics.RuntimeUiStageV1;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.AccountCalendarWindowV1;
import org.sectorbourse.ui.ActionRouteParserV1;
import org.sectorbourse.ui.CampaignPauseIntentV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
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
      exitPlanError = null;
      if (exitPlanMode == ExitPlanMode.TRAILING_STOP) {
        // 移动止损同时依赖激活价和回撤距离；切换模式时立即按当前回撤档位重算激活价，
        // 避免界面显示 5% 回撤却沿用固定止盈的旧触发价。
        exitPlanTriggerBasis = ExitPlanTriggerBasis.ABSOLUTE_PRICE;
        exitPlanPriceDraft = exitPlanPriceFromDistance(exitPlanTrailingDistanceBps);
      } else {
        // 固定止盈/止损默认回到保证金收益口径，并从当前百分比草稿重算触发价。
        exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;
        restoreExitPlanPercentTrigger();
      }
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_EXIT_PLAN_BASIS_PREFIX)) {
      exitPlanTriggerBasis =
          ExitPlanTriggerBasis.parse(
              ((String) optionData).substring(OPTION_EXIT_PLAN_BASIS_PREFIX.length()));
      if (exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT) {
        restoreExitPlanPercentTrigger();
      } else {
        exitPlanPriceDraft = defaultExitPlanPriceText();
      }
      exitPlanError = null;
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_EXIT_PLAN_PERCENT_PRESET_PREFIX)) {
      // 快捷档位只更新当前退出计划草稿，不直接提交订单；范围守卫让损坏的动作字符串
      // 失败关闭，不能把越界百分比写进状态。
      Integer parsedBps =
          ActionRouteParserV1.parseUnsignedIntSuffix(
              (String) optionData, OPTION_EXIT_PLAN_PERCENT_PRESET_PREFIX);
      if (parsedBps == null) {
        return;
      }
      int bps = parsedBps.intValue();
      if (bps < 100 || bps > 20_000) {
        return;
      }
      exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;
      setExitPlanPercentBps(bps);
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
    if (OPTION_EXIT_PLAN_QUANTITY_EDIT.equals(optionData)) {
      // 退出比例仍允许 1%–100% 的任意整数；常用档位走快捷按钮，自定义值复用数值输入层，
      // 避免连续滑杆难精确命中且拖动过程中反复重建面板。
      ui().openNumericInput(NumericInputTarget.EXIT_PLAN_QUANTITY_PERCENT);
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_EXIT_PLAN_RATIO_PREFIX)) {
      Integer parsedPercent =
          ActionRouteParserV1.parseUnsignedIntSuffix(
              (String) optionData, OPTION_EXIT_PLAN_RATIO_PREFIX);
      if (parsedPercent == null) {
        return;
      }
      int percent = parsedPercent.intValue();
      if (percent >= POSITION_CLOSE_MIN_PERCENT && percent <= POSITION_CLOSE_MAX_PERCENT) {
        // 快捷比例只改退出计划草稿，提交仍由“创建自动退出计划”统一执行；
        // 这样切换档位不会提前发送任何订单。
        exitPlanQuantityPercentage = percent;
        ui().renderLocal();
      }
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_EXIT_PLAN_DISTANCE_PREFIX)) {
      Integer parsedBps =
          ActionRouteParserV1.parseUnsignedIntSuffix(
              (String) optionData, OPTION_EXIT_PLAN_DISTANCE_PREFIX);
      if (parsedBps == null) {
        return;
      }
      int bps = parsedBps.intValue();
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
      preparePositionCloseDraft(positionClosePercentageDraft);
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_POSITION_CLOSE_RATIO_PREFIX)) {
      int percent =
          Integer.parseInt(
              ((String) optionData).substring(OPTION_POSITION_CLOSE_RATIO_PREFIX.length()));
      if (percent >= POSITION_CLOSE_MIN_PERCENT && percent <= POSITION_CLOSE_MAX_PERCENT) {
        // 仓位卡上的比例按钮只更新待提交比例；只有点击“填入平仓单”才写入主票据，
        // 让选择比例与实际填单成为两个清晰步骤，避免预览选择时悄悄改写票据。
        positionClosePercentageDraft = percent;
        ui().renderLocal();
      }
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
      chartViewport =
          PriceChartViewportV1.create(
              chartViewport.totalPoints(), chartPeriod.defaultVisiblePointCount());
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
      PriceChartPeriodV1 nextPeriod = nextChartPeriod(chartPeriod);
      recordChartPeriodChange(nextPeriod);
      chartPeriod = nextPeriod;
      if (nextPeriod == PriceChartPeriodV1.TICK) {
        chartMode = ChartMode.LINE;
        chartViewport = PriceChartViewportV1.create(0, PriceChartViewportV1.MIN_VISIBLE_POINTS);
      } else {
        chartViewport = PriceChartViewportV1.initial(0);
      }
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
      if (nextPeriod == PriceChartPeriodV1.TICK) {
        chartMode = ChartMode.LINE;
        chartViewport = PriceChartViewportV1.create(0, PriceChartViewportV1.MIN_VISIBLE_POINTS);
      } else {
        chartViewport = PriceChartViewportV1.initial(0);
      }
      chartPriceViewport = PriceChartPriceViewportV1.initial();
      chartViewportPreset = null;
      clearChartHover();
      ui().rebuildChartRegion();
      return;
    }
    if (OPTION_CHART_INDICATOR_CYCLE.equals(optionData)) {
      chartIndicator = nextChartIndicator(chartIndicator);
      clearChartHover();
      ui().rebuildChartRegion();
      return;
    }
    if (OPTION_CHART_VOLUME.equals(optionData)
        || OPTION_CHART_MACD.equals(optionData)
        || OPTION_CHART_KDJ.equals(optionData)) {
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
      if (requested != assetFilter) {
        assetFilterSlideFrom = assetFilter;
        assetFilterSlideStartNanos = System.nanoTime();
        marketRegionRebuildRequested = true;
        marketPage = 0;
        marketScreenerPage = 0;
        marketSectorFilter = null;
        marketCompanyCardOpen = false;
      }
      assetFilter = requested;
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
    if (OPTION_MARKET_RANKING_OPEN.equals(optionData)) {
      marketCompanyCardOpen = false;
      ui().openMarketRankingOverlay();
      return;
    }
    if (OPTION_MARKET_RANKING_CLOSE.equals(optionData)) {
      ui().closeMarketRankingOverlay();
      ui().renderLocal();
      return;
    }
    if (OPTION_MARKET_COMPANY_CARD_CLOSE.equals(optionData)) {
      if (marketCompanyCardOpen) {
        marketCompanyCardOpen = false;
        ui().renderLocal();
      }
      return;
    }
    if (OPTION_MARKET_INDUSTRY_FILTER.equals(optionData)) {
      ui().openMarketIndustryFilterPopover();
      return;
    }
    if (OPTION_MARKET_HEATMAP_INDUSTRY.equals(optionData)
        || OPTION_MARKET_HEATMAP_COMPANY.equals(optionData)) {
      MarketHeatmapScope requested =
          OPTION_MARKET_HEATMAP_COMPANY.equals(optionData)
              ? MarketHeatmapScope.COMPANY
              : MarketHeatmapScope.INDUSTRY;
      boolean changed = requested != marketHeatmapScope;
      if (changed) {
        marketCompanyCardOpen = false;
        marketHeatmapScope = requested;
        marketScreenerPage = 0;
      }
      // “行业”是顶层全景入口；从某行业下钻后的公司热力图点回行业时，
      // 同步清掉行业条件才能回到完整板块图，避免只剩一个孤立行业色块。
      if (requested == MarketHeatmapScope.INDUSTRY && marketSectorFilter != null) {
        marketCompanyCardOpen = false;
        marketSectorFilter = null;
        marketScreenerPage = 0;
        changed = true;
      }
      if (changed) {
        ui().renderLocal();
      }
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_MARKET_SCREENER_VIEW_PREFIX)) {
      MarketScreenerContentV1.ViewV1 requested =
          MarketScreenerContentV1.ViewV1.valueOf(
              ((String) optionData).substring(OPTION_MARKET_SCREENER_VIEW_PREFIX.length()));
      if (requested != marketScreenerMode) {
        marketCompanyCardOpen = false;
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
        marketCompanyCardOpen = false;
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
      ui().closeMarketIndustryFilterPopover();
      // 行选择回调所在浮层已先清状态；这里再次幂等关闭，覆盖热力块点击与测试直调的入口。
      ui().closeMarketRankingOverlay();
      marketSectorFilter = sectorId.isEmpty() ? null : sectorId;
      marketCompanyCardOpen = false;
      // 行业块点击采用真实市场热力图的逐层下钻语义：仍停留在热力图，
      // 自动切到该行业的公司色块；只有玩家主动切页签才进入普通列表。
      marketScreenerMode = MarketScreenerContentV1.ViewV1.HEATMAP;
      marketHeatmapScope = MarketHeatmapScope.COMPANY;
      marketScreenerPage = 0;
      CommittedSnapshotV1 snapshot = displaySnapshot().orElse(null);
      if (snapshot != null && marketSectorFilter != null) {
        // 下钻后若当前右侧检查器仍指向别的行业，会与色块集合显得脱节；
        // 只在该公司不在新筛选集合时改选首个可见公司，原本就在行业内的选择保持不变。
        List<String> candidates =
            marketScreenerFilteredIds(snapshot, sortedMarketIdsForActiveFilter(snapshot));
        if (!candidates.isEmpty()
            && (selectedInstrumentId == null || !candidates.contains(selectedInstrumentId))) {
          selectInstrument(candidates.get(0));
        }
      }
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_MARKET_SCREENER_SELECT_PREFIX)) {
      String instrumentId =
          ((String) optionData).substring(OPTION_MARKET_SCREENER_SELECT_PREFIX.length());
      selectInstrument(instrumentId);
      // 只有公司热力图的色块点击会打开浮卡；列表行点击仍只切换检查器和交易标的。
      marketCompanyCardOpen =
          marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
              && marketHeatmapScope == MarketHeatmapScope.COMPANY;
      ui().renderLocal();
      return;
    }
    if (OPTION_COMPANY_SEARCH_APPLY.equals(optionData)) {
      companyListScrollRow = 0;
      if (ui().refreshCompanyRailContentInPlace()) {
        return;
      }
      marketRegionRebuildRequested = true;
      ui().renderLocal();
      return;
    }
    if (OPTION_COMPANY_FACTION_CYCLE.equals(optionData)) {
      // 会话层只决定“打开势力筛选”，宿主 UI hooks 负责把 retained 浮层锚定到真实按钮；
      // 这样会话控制器不依赖具体布局树，也能被无宿主的契约测试直接驱动。
      ui().openCompanyFilterPopover(true);
      return;
    }
    if (OPTION_COMPANY_INDUSTRY_CYCLE.equals(optionData)) {
      ui().openCompanyFilterPopover(false);
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_COMPANY_FACTION_SELECT_PREFIX)) {
      String value =
          ((String) optionData).substring(OPTION_COMPANY_FACTION_SELECT_PREFIX.length()).trim();
      ui().closeCompanyFilterPopover();
      companyFactionFilterId = value.isEmpty() ? null : value;
      companyListScrollRow = 0;
      if (ui().refreshCompanyRailContentInPlace()) {
        return;
      }
      marketRegionRebuildRequested = true;
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_COMPANY_INDUSTRY_SELECT_PREFIX)) {
      String value =
          ((String) optionData).substring(OPTION_COMPANY_INDUSTRY_SELECT_PREFIX.length()).trim();
      ui().closeCompanyFilterPopover();
      companyIndustryFilterId = value.isEmpty() ? null : value;
      companyListScrollRow = 0;
      if (ui().refreshCompanyRailContentInPlace()) {
        return;
      }
      marketRegionRebuildRequested = true;
      ui().renderLocal();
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
      companyListScrollRow = 0;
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
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_ORDER_FILTER_PREFIX)) {
      org.sectorbourse.ui.OrdersViewFilterV1 requested =
          org.sectorbourse.ui.OrdersViewFilterV1.fromId(
              ((String) optionData).substring(OPTION_ORDER_FILTER_PREFIX.length()));
      if (requested != null && requested != ordersViewFilter) {
        ordersViewFilter = requested;
        selectedOrderId = null;
        ordersSearchFocused = false;
        ui().renderLocal();
      }
      return;
    }
    if (OPTION_ORDER_HISTORY_TOGGLE.equals(optionData)) {
      terminalOrderHistory = !terminalOrderHistory;
      orderFilter = OrderFilter.ALL;
      ordersViewFilter = org.sectorbourse.ui.OrdersViewFilterV1.ALL;
      selectedOrderId = null;
      ordersSearchQuery = "";
      ordersSearchFocused = false;
      ui().renderLocal();
      return;
    }
    if (OPTION_ORDER_SORT_RECENT.equals(optionData)) {
      ordersSortRecentFirst = !ordersSortRecentFirst;
      ordersSearchFocused = false;
      ui().renderLocal();
      return;
    }
    if (OPTION_ORDER_SEARCH_APPLY.equals(optionData)) {
      ordersSearchFocused = true;
      if (!ui().refreshOrdersContentInPlace()) {
        ui().renderLocal();
      }
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_SELECT_ORDER_PREFIX)) {
      selectedOrderId = ((String) optionData).substring(OPTION_SELECT_ORDER_PREFIX.length());
      openCompactInspector();
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_ORDER_VIEW_COMPANY_PREFIX)) {
      String instrumentId =
          ((String) optionData).substring(OPTION_ORDER_VIEW_COMPANY_PREFIX.length());
      if (!instrumentId.trim().isEmpty()) {
        // 订单检查器的“查看公司”必须同步选择同一标的，再进入公司研究页；
        // 这样右侧详情与主内容使用同一公司，不会停留在订单页所选之外的旧公司。
        selectInstrument(instrumentId);
        marketCompanyCardOpen = false;
        navigation = navigation.select(org.sectorbourse.ui.WorkspaceId.COMPANY_RESEARCH);
        setFeedback(null, false);
        workstationInspectorOpen = true;
        workstationRebuildPending = nativeWorkstation;
        ui().renderLocal();
      }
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
    if (OPTION_ACCOUNT_CALENDAR_PREVIOUS.equals(optionData)) {
      // 年历按整年翻页，月历按游戏月翻页；两者共用同一个入口但必须操作各自合法的日期窗口。
      if (accountCalendarScope == org.sectorbourse.ui.AccountCalendarScopeV1.YEAR) {
        shiftAccountCalendarYear(-1);
      } else {
        shiftAccountCalendarMonth(-1);
      }
      ui().renderLocal();
      return;
    }
    if (OPTION_ACCOUNT_CALENDAR_NEXT.equals(optionData)) {
      if (accountCalendarScope == org.sectorbourse.ui.AccountCalendarScopeV1.YEAR) {
        shiftAccountCalendarYear(1);
      } else {
        shiftAccountCalendarMonth(1);
      }
      ui().renderLocal();
      return;
    }
    if (OPTION_ACCOUNT_CALENDAR_OPEN.equals(optionData)) {
      // 首次进入或恢复会话时对齐今天；已有合法选中日则保留，避免从全屏日历返回后丢失位置。
      if (accountCalendarSelectedDay == Long.MIN_VALUE) {
        resetAccountCalendarToToday();
      }
      accountCalendarOpen = true;
      ui().renderLocal();
      return;
    }
    if (OPTION_ACCOUNT_CALENDAR_CLOSE.equals(optionData)) {
      // 关闭按钮只退出全屏日历子页，回到账户总览；不修改账本、选中日期或活动页签。
      accountCalendarOpen = false;
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_ACCOUNT_CALENDAR_SCOPE_PREFIX)) {
      org.sectorbourse.ui.AccountCalendarScopeV1 requested =
          org.sectorbourse.ui.AccountCalendarScopeV1.fromId(
              ((String) optionData).substring(OPTION_ACCOUNT_CALENDAR_SCOPE_PREFIX.length()));
      if (requested != null && requested != accountCalendarScope) {
        accountCalendarScope = requested;
        if (requested == org.sectorbourse.ui.AccountCalendarScopeV1.YEAR) {
          // 切到年历必须以选中日所属年份为锚点，不能把月份窗口里的周期和月号拆开保存。
          long today = accountCalendarToday();
          long year =
              accountCalendarSelectedDay == Long.MIN_VALUE
                  ? (today < 0L
                      ? 0L
                      : today / org.sectorbourse.ui.AccountCalendarWindowV1.DAYS_PER_YEAR)
                  : accountCalendarSelectedDay
                      / org.sectorbourse.ui.AccountCalendarWindowV1.DAYS_PER_YEAR;
          accountCalendarCycle = Math.max(0L, year);
        } else if (accountCalendarSelectedDay >= 0L) {
          long year =
              accountCalendarSelectedDay
                  / org.sectorbourse.ui.AccountCalendarWindowV1.DAYS_PER_YEAR;
          long yearStart = year * org.sectorbourse.ui.AccountCalendarWindowV1.DAYS_PER_YEAR;
          accountCalendarCycle = year;
          accountCalendarMonth =
              (int)
                      ((accountCalendarSelectedDay - yearStart)
                          / org.sectorbourse.ui.AccountCalendarWindowV1.DAYS_PER_MONTH)
                  + 1;
        }
        ui().renderLocal();
      }
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_ACCOUNT_CALENDAR_METRIC_PREFIX)) {
      org.sectorbourse.ui.AccountCalendarMetricV1 requested =
          org.sectorbourse.ui.AccountCalendarMetricV1.fromId(
              ((String) optionData).substring(OPTION_ACCOUNT_CALENDAR_METRIC_PREFIX.length()));
      if (requested != null && requested != accountCalendarMetric) {
        accountCalendarMetric = requested;
        ui().renderLocal();
      }
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_ACCOUNT_POSITION_FILTER_PREFIX)) {
      org.sectorbourse.ui.AccountPositionFilterV1 requested =
          org.sectorbourse.ui.AccountPositionFilterV1.fromId(
              ((String) optionData).substring(OPTION_ACCOUNT_POSITION_FILTER_PREFIX.length()));
      if (requested != null && requested != accountPositionFilter) {
        accountPositionFilter = requested;
        ui().renderLocal();
      }
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_ACCOUNT_POSITION_SELECT_PREFIX)) {
      String instrumentId =
          ((String) optionData).substring(OPTION_ACCOUNT_POSITION_SELECT_PREFIX.length()).trim();
      // 持仓行选择只影响检查器联动，不改变真实仓位、资金或账本；仍经过统一按钮路由，
      // 这样数据链清单、输入日志和焦点恢复都能看见同一条生产动作。
      if (!instrumentId.isEmpty() && !instrumentId.equals(selectedAccountPositionRowId)) {
        selectedAccountPositionRowId = instrumentId;
        ui().renderLocal();
      }
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_ACCOUNT_CALENDAR_DAY_PREFIX)) {
      String raw = ((String) optionData).substring(OPTION_ACCOUNT_CALENDAR_DAY_PREFIX.length());
      try {
        long day = Long.parseLong(raw);
        if (day >= 0L) {
          long today = accountCalendarToday();
          // 年历允许一次点击其他月份；不能拿当前显示月份做 select，否则合法日期会被静默拒绝。
          // selectAcrossMonths 会先由游戏日反推出真实周期/月份，再复用统一的未来日与窗口校验。
          AccountCalendarWindowV1 current =
              AccountCalendarWindowV1.normalize(
                  accountCalendarCycle, accountCalendarMonth, accountCalendarSelectedDay, today);
          AccountCalendarWindowV1 window = current.selectAcrossMonths(day, today);
          accountCalendarCycle = window.cycle();
          accountCalendarMonth = window.month();
          accountCalendarSelectedDay = window.selectedDay();
          ui().renderLocal();
        }
      } catch (NumberFormatException ignored) {
        // 非法选项文本不改变日历选择，保持当前只读视图。
      }
      return;
    }
    if (OPTION_COMPANY_RESEARCH_TAB.equals(optionData)) {
      companyResearchSection = CompanyResearchSectionV1.NEWS;
      companyNewsPage = 0;
      companyNewsDetailRowId = "";
      workstationRebuildPending = nativeWorkstation;
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_COMPANY_NEWS_FILTER_PREFIX)) {
      String requestedId =
          ((String) optionData)
              .substring(OPTION_COMPANY_NEWS_FILTER_PREFIX.length())
              .trim()
              .toLowerCase(Locale.ROOT);
      CompanyResearchContentV1.NewsCategoryV1 requested = null;
      for (CompanyResearchContentV1.NewsCategoryV1 category :
          CompanyResearchContentV1.NewsCategoryV1.values()) {
        if (category.id().equals(requestedId)) {
          requested = category;
          break;
        }
      }
      // 非法筛选分类保持当前视图；合法切换清空旧详情行并回到首条卡片，避免留下旧筛选的 Modal。
      if (requested != null) {
        companyNewsFilter = requested;
        companyNewsPage = 0;
        companyNewsDetailRowId = "";
        workstationRebuildPending = nativeWorkstation;
        ui().renderLocal();
      }
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_COMPANY_NEWS_OPEN_PREFIX)) {
      String rowId =
          ((String) optionData).substring(OPTION_COMPANY_NEWS_OPEN_PREFIX.length()).trim();
      if (!rowId.isEmpty()) {
        companyNewsDetailRowId = rowId;
        workstationRebuildPending = nativeWorkstation;
        ui().renderLocal();
      }
      return;
    }
    if (OPTION_COMPANY_NEWS_CLOSE.equals(optionData)) {
      companyNewsDetailRowId = "";
      workstationRebuildPending = nativeWorkstation;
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
      AccountActivityModeV1 requested =
          AccountActivityModeV1.fromId(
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
      // 返回键遵守页面层级：若当前停在账户日历，先退出日历而不是跨过账户页直接回上一工作区。
      if (navigation.current() == WorkspaceId.ACCOUNT && accountCalendarOpen) {
        accountCalendarOpen = false;
        workstationInspectorOpen = true;
        workstationRebuildPending = nativeWorkstation;
        ui().renderLocal();
        return;
      }
      navigation = navigation.back();
      if (navigation.current() != WorkspaceId.MARKETS) {
        marketCompanyCardOpen = false;
      }
      workstationInspectorOpen = true;
      workstationRebuildPending = nativeWorkstation;
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String && ((String) optionData).startsWith(OPTION_WORKSPACE_PREFIX)) {
      String workspaceId = ((String) optionData).substring(OPTION_WORKSPACE_PREFIX.length());
      WorkspaceId target = parseWorkspace(workspaceId);
      if (displaySettings.canNavigateTo(target)) {
        WorkspaceId previous = navigation.current();
        boolean changed = previous != target;
        // 全屏日历是账户工作区的子页：再次点击已选中的“账户”应退回总览，切到其他工作区也清理该子页，
        // 防止稍后回到账户时意外重新打开旧日历并让玩家误以为退出了。
        boolean closeCalendar =
            accountCalendarOpen
                && (target != WorkspaceId.ACCOUNT || (!changed && previous == WorkspaceId.ACCOUNT));
        if (closeCalendar) {
          accountCalendarOpen = false;
        }
        navigation = navigation.select(target);
        if (target != WorkspaceId.MARKETS) {
          marketCompanyCardOpen = false;
        }
        if (changed || closeCalendar) {
          // 顶栏切换后上一页的拒绝/恢复提示不再对应当前页面，避免橙色错误条跨页面常驻。
          setFeedback(null, false);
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
        workstationRebuildPending = nativeWorkstation && (changed || closeCalendar);
      }
      ui().render();
      return;
    }
    if (OPTION_REFRESH.equals(optionData)) {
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
    if (OPTION_ACCOUNT_REPAY_DEBT.equals(optionData)) {
      repayAccountDebt();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_ACCOUNT_WALLET_PRESET_PREFIX)) {
      String preset =
          ((String) optionData)
              .substring(OPTION_ACCOUNT_WALLET_PRESET_PREFIX.length())
              .trim()
              .toLowerCase(java.util.Locale.ROOT);
      String value;
      if ("1k".equals(preset)) {
        value = "1000";
      } else if ("10k".equals(preset)) {
        value = "10000";
      } else if ("all".equals(preset)) {
        Optional<CommittedSnapshotV1> snapshot = displaySnapshot();
        long credits =
            snapshot.isPresent()
                ? Math.max(0L, snapshot.get().availableToWithdrawMinorUnits() / 10_000L)
                : 0L;
        value = Long.toString(credits);
      } else {
        return;
      }
      // 账户卡只保留一个金额输入框；同步两份草稿后存入/取出都使用玩家刚看到的数值。
      walletDepositDraft = value;
      walletWithdrawalDraft = value;
      ui().renderLocal();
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
      selectCatalogCompany(
          ((String) optionData).substring(OPTION_SELECT_CATALOG_COMPANY_PREFIX.length()));
      ui().renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_SELECT_MARKET_PREFIX)) {
      selectInstrument(((String) optionData).substring(OPTION_SELECT_MARKET_PREFIX.length()));
      marketCompanyCardOpen = false;
      openCompactInspector();
      if (navigation.current() == WorkspaceId.MARKETS) {
        navigation = navigation.select(WorkspaceId.INSTRUMENT);
      }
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
    // 使用穷举 switch 表达式而不是带 default 的语句：新增 NumericInputTarget 时
    // 编译器会强制补齐标题，避免按钮能打开弹窗却在构建阶段才抛 AssertionError。
    return switch (numericInputTarget) {
      case QUANTITY -> label("sxb.ui.input.quantity_title", "ORDER QUANTITY");
      case PRICE ->
          ticketMode == TicketMode.STOP
              ? label("sxb.ui.workstation.trigger_price", "TRIGGER PRICE")
              : label("sxb.ui.workstation.limit_price", "LIMIT PRICE");
      case EXIT_PLAN_PRICE -> label("sxb.ui.exit_plan.trigger", "EXIT TRIGGER PRICE");
      case EXIT_PLAN_PERCENT -> label("sxb.ui.exit_plan.return_percent", "PROFIT / LOSS PERCENT");
      case EXIT_PLAN_QUANTITY_PERCENT -> label("sxb.ui.exit_plan.quantity_title", "EXIT RATIO (%)");
      case CREDITS_DEPOSIT -> label("sxb.ui.wallet.custom_deposit", "CUSTOM DEPOSIT");
      case CREDITS_WITHDRAW -> label("sxb.ui.wallet.custom_withdraw", "CUSTOM WITHDRAWAL");
    };
  }

  /** 数量和信用点只接受整数；价格与收益率允许一个小数点。 */
  TextInputStateV1.ModeV1 numericInputMode() {
    return switch (numericInputTarget) {
      case QUANTITY, CREDITS_DEPOSIT, CREDITS_WITHDRAW, EXIT_PLAN_QUANTITY_PERCENT ->
          TextInputStateV1.ModeV1.POSITIVE_INTEGER;
      case PRICE, EXIT_PLAN_PRICE, EXIT_PLAN_PERCENT -> TextInputStateV1.ModeV1.POSITIVE_DECIMAL;
    };
  }

  void numericInputTextChanged(String value) {
    numericInputDraft = value == null ? "" : value;
    numericInputError = null;
    ui().refreshNumericInputOverlay();
  }

  String numericInputPrompt() {
    return switch (numericInputTarget) {
      case QUANTITY -> label("sxb.ui.input.quantity_prompt", "Type digits, then press Enter.");
      case PRICE -> label("sxb.ui.input.price_prompt", "Type a price, then press Enter.");
      case EXIT_PLAN_PRICE ->
          label(
              "sxb.ui.exit_plan.price_prompt", "Type a positive trigger price, then press Enter.");
      case EXIT_PLAN_PERCENT ->
          label(
              "sxb.ui.exit_plan.percent_prompt",
              "Type a positive position return percentage, then press Enter.");
      case EXIT_PLAN_QUANTITY_PERCENT ->
          label("sxb.ui.exit_plan.quantity_prompt", "Enter an exit percentage from 1 to 100.");
      case CREDITS_DEPOSIT, CREDITS_WITHDRAW ->
          label("sxb.ui.input.credits_prompt", "Enter a whole number of credits.");
    };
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
        case EXIT_PLAN_QUANTITY_PERCENT:
          // 自定义退出比例复用整数键盘层；解析后仍严格限制在 1%–100%，
          // 失败时不修改原值，成功时保留底层退出计划弹窗并在重绘后更新选中档位。
          long exitPercent = PLAYER_NUMERIC_INPUT.parseQuantity(numericInputDraft);
          if (exitPercent < POSITION_CLOSE_MIN_PERCENT
              || exitPercent > POSITION_CLOSE_MAX_PERCENT) {
            throw new IllegalArgumentException("exit-plan percentage must be within 1..100");
          }
          exitPlanQuantityPercentage = (int) exitPercent;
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
    long startedNanos = System.nanoTime();
    try {
      snapshot = snapshotProvider.get();
    } finally {
      RuntimePerformanceTelemetryV1.recordUiStage(
          RuntimeUiStageV1.ECONOMY_REFRESH, Math.max(0L, System.nanoTime() - startedNanos));
    }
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
      selectCatalogCompany(key.substring("catalog:".length()));
    }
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
    companyListScrollRow = 0;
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
    Objects.requireNonNull(current, "current");
    Objects.requireNonNull(market, "market");
    SessionPresenterProjectionV1 projected = sessionPresenterProjection(current);
    if (!projected.hasTicketMarginPreview) {
      ticketMarginPreview = null;
      return;
    }
    ticketMarginPreview =
        new MarginLongPreviewV1(
            effectiveTicketMarginLeverage(),
            Money.ofMinorUnits(projected.ticketMarginPreviewInitialMarginMinorUnits),
            Money.ofMinorUnits(projected.ticketMarginPreviewMaintenanceMarginMinorUnits),
            Quantity.ofUnits(projected.ticketMarginPreviewMaxBuyUnits),
            projected.hasTicketMarginPreviewLiquidationPrice
                ? Price.ofRaw(projected.ticketMarginPreviewLiquidationPriceRaw)
                : null);
  }

  void applyDirectionColorConvention(
      TerminalDisplaySettingsV1 settings, TerminalLocalization localization) {
    String locale = localization == null ? "" : localization.requestedLocale();
    // 外观模式必须先在共享色板与活动主题中激活；后续组件构造和 GL 绘制才能得到同一份深浅颜色。
    UiTheme.activateThemeMode(settings.themeMode());
    UiTheme.activateDirectionConvention(settings.directionColorConvention(), locale);
    // 工作台绘制常量持有 Color 快照；在同一主线程重建主题后同步刷新，避免继续使用旧模式颜色。
    TradingTerminalWorkstationStateV1.refreshThemeColors();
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

  /** 以当前百分比草稿恢复收益型触发价；草稿无效时回落到界面默认 10%。 */
  private void restoreExitPlanPercentTrigger() {
    int bps = 1_000;
    try {
      bps =
          Math.max(
              100, Math.min(20_000, PLAYER_NUMERIC_INPUT.parsePercentBps(exitPlanPercentDraft)));
    } catch (IllegalArgumentException failure) {
      bps = 1_000;
    }
    setExitPlanPercentBps(bps);
  }

  void submitExitPlan() {
    Optional<CommittedOrderContext> context = committedOrderContext();
    OptionalLong sellable = sellableQuantity(runtimeSnapshot);
    OptionalLong mark = selectedCleanMarkRaw();
    if (!context.isPresent() || !sellable.isPresent() || !mark.isPresent()) {
      exitPlanError = label("sxb.ui.exit_plan.unavailable", "当前没有可用持仓或行情。");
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
              "sxb.ui.order.filter_blocked",
              "Equity orders cannot be submitted under the current asset filter.",
              "当前资产筛选下不能提交股票订单。"),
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
        logUiSummary(
            "orderPreview=rejected reason=" + shortPreview.get().reasonCode().orElse("UNKNOWN"));
        setFeedback(shortPreviewRejectedText(shortPreview.get()), true);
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

  /** 把空头预览的稳定阻断码映射成玩家可执行的具体提示，避免统一落到通用不可用。 */
  private String shortPreviewRejectedText(StockShortPreviewV1 preview) {
    String reason = preview.reasonCode().orElse("");
    switch (reason) {
      case "ACCOUNT_INDEBTED":
        return label(
            "sxb.ui.order.short_reason.account_indebted", "Clear debt before opening a short.");
      case "NO_BORROW_POOL":
        return label("sxb.ui.order.short_reason.no_borrow_pool", "No borrow pool for this stock.");
      case "INSUFFICIENT_BORROW":
        return label(
            "sxb.ui.order.short_reason.insufficient_borrow",
            "Not enough shares available to borrow.");
      case "INSUFFICIENT_CASH":
        return orderReasonText(OrderReasonCode.INSUFFICIENT_CASH);
      default:
        return label(
            "sxb.ui.order.short_preview_rejected",
            "Short selling is unavailable now. Check borrow availability, margin, and price"
                + " limits.");
    }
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

  /**
   * 使用钱包 REPAYMENT 模式偿还未清的融资、无担保债务和应付费用。
   *
   * <p>金额完全取自已提交风险投影；钱包恢复状态不完整时 fail-closed，不提交任何部分写入。 Rust 侧仍负责再次计算可偿还上限、幂等与账务提交，本方法不把可用现金当作可还款金额。
   */
  void repayAccountDebt() {
    WalletRecoverySnapshotV1 recovery = walletRecoverySnapshot();
    if (!recovery.normalWalletOperationsAllowed()) {
      setFeedback(walletRecoveryBlockedText(), true);
      ui().render();
      return;
    }
    Optional<CommittedSnapshotV1> snapshot = displaySnapshot();
    if (!snapshot.isPresent()) {
      setFeedback(
          label(
              "sxb.ui.wallet.runtime_unavailable",
              "The wallet service is temporarily unavailable."),
          true);
      ui().render();
      return;
    }
    Optional<RiskAccountProjectionReadViewV1> projection = riskAccountProjection(snapshot.get());
    StockRiskSnapshotV1 risk =
        projection.isPresent() && projection.get().riskSnapshot().isPresent()
            ? projection.get().riskSnapshot().get()
            : null;
    long outstanding;
    try {
      outstanding =
          risk == null
              ? 0L
              : Math.addExact(
                  Math.addExact(risk.loan().minorUnits(), risk.debt().minorUnits()),
                  risk.payable().minorUnits());
    } catch (ArithmeticException overflow) {
      setFeedback(
          label("sxb.ui.wallet.repay_overflow", "Outstanding debt exceeds the supported range."),
          true);
      ui().render();
      return;
    }
    if (outstanding <= 0L) {
      setFeedback(
          label("sxb.ui.wallet.outcome.nothing_to_repay", "Nothing needs repayment"), false);
      ui().renderLocal();
      return;
    }
    String suffix = nextCommandSuffix("wallet-repay-" + outstanding);
    Optional<WalletShortTransactionResultV1> result =
        commandProvider.executeWalletTransaction(
            WalletShortTransactionModeV1.REPAYMENT,
            Money.ofMinorUnits(outstanding),
            "sxb-" + suffix);
    if (!result.isPresent()) {
      setFeedback(
          label(
              "sxb.ui.wallet.runtime_unavailable",
              "The wallet recovery service is temporarily unavailable."),
          true);
      ui().render();
      return;
    }
    setFeedback(walletResultText(result.get()), walletNeedsAttention(result.get()));
    ui().render();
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
    List<String> orderIds =
        sessionPresenterProjection(runtimeSnapshot.get()).activeAutoBatchOrderIds;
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
