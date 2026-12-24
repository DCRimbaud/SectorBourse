/*
 * 职责：把已提交快照、风险和公司投影转换为稳定的只读展示文本与图表/列表输入。
 * 边界：不执行命令、不触发持久化副作用；所有业务结果来自 Rust committed ViewModel。
 * 线程/生命周期：只由战役主线程上的 TradingTerminalSessionController 持有与释放。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.StarsectorCampaignStartSettings;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.StarsectorCompanySettings;
import org.sectorbourse.adapters.starsector.StarsectorOrderSettings;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.market.StarsectorIndustryDisruptionValuationPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeDomainAdapterV1;
import org.sectorbourse.adapters.starsector.observation.GameCommodityObservation;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameIndustryObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.trading.OrderTicketQuantityProjectionV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorMarketReturnPresentationProjectionV1.ViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingNavigationViewV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeRevisionPortV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogIdentityModeV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyCategoryResolverV1;
import org.sectorbourse.contracts.company.CompanyIdentityV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.economy.EconomyClassificationStatusV1;
import org.sectorbourse.contracts.economy.EconomyIndustryObservationV1;
import org.sectorbourse.contracts.economy.EconomySectorClassificationV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionBatchV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.execution.OrderFillPolicy;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationGapReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.MarketPerformancePeriodV1;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartViewportPresetV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.RuntimeSnapshotDisplayPolicyV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;
import sxb.protocol.SxbNpcEquityBootstrapPlanValuationPolicyViewV1T;

abstract class TradingTerminalSessionPresenterV1 extends TradingTerminalSessionStateV1 {
  static boolean isExitPlanAction(Object optionData) {
    if (!(optionData instanceof String)) {
      return false;
    }
    String action = (String) optionData;
    return action.startsWith(OPTION_EXIT_PLAN_MODE_PREFIX)
        || action.startsWith(OPTION_EXIT_PLAN_BASIS_PREFIX)
        || action.startsWith(OPTION_EXIT_PLAN_DISTANCE_PREFIX)
        || OPTION_EXIT_PLAN_PRICE_EDIT.equals(action)
        || OPTION_EXIT_PLAN_PERCENT_EDIT.equals(action)
        || OPTION_EXIT_PLAN_TIF_DAY.equals(action)
        || OPTION_EXIT_PLAN_TIF_GTC.equals(action)
        || OPTION_EXIT_PLAN_APPLY.equals(action)
        || OPTION_EXIT_PLAN_CANCEL.equals(action);
  }

  static String safeActionId(Object optionData) {
    if (optionData == null) {
      return "null";
    }
    String value = String.valueOf(optionData);
    if (value.startsWith(OPTION_SELECT_MARKET_PREFIX)) {
      return "select-market";
    }
    if (value.startsWith(OPTION_SELECT_CATALOG_COMPANY_PREFIX)) {
      return "select-company-catalog";
    }
    if (value.startsWith(OPTION_SELECT_COMMODITY_PREFIX)) {
      return "select-commodity";
    }
    if (value.startsWith(OPTION_CANCEL_PREFIX)) {
      return "cancel-order";
    }
    if (value.startsWith(OPTION_TEST_PREFIX)) {
      return value;
    }
    return value.length() > 80 ? value.substring(0, 80) : value;
  }

  void logUiSummary(String message) {
    uiRuntimeLog.summary(message);
  }

  void logUiDetailed(String message) {
    uiRuntimeLog.detailed(message);
  }

  void logUiWarning(String message, Throwable failure) {
    logUiSummary("WARN " + message);
    if (failure == null) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-UI-WARN", message);
    } else {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-UI-WARN", message, failure);
    }
  }

  static boolean containsCommodity(
      ProductQuoteUiProvider.ProductQuoteUiViewV1 view,
      ProductQuoteUiProvider.ProductQuoteKeyV1 key) {
    for (ProductQuoteUiProvider.ProductQuoteV1 quote : view.quotes()) {
      if (commodityQuoteMatchesKey(quote, key)) {
        return true;
      }
    }
    return false;
  }

  static boolean commodityQuoteMatchesKey(
      ProductQuoteUiProvider.ProductQuoteV1 quote, ProductQuoteUiProvider.ProductQuoteKeyV1 key) {
    return quote.sourceModId().equals(key.sourceModId())
        && quote.commodityId().equals(key.commodityId());
  }

  /** 股票订单动作只允许在股票相关筛选下进入。 */
  boolean allowsEquityOrderActions() {
    return assetFilter != AssetFilter.FUTURES;
  }

  boolean isProductQuoteVisible() {
    return isCommodityWorkspaceActive();
  }

  boolean isCommodityDetailActive() {
    return selectedCommodityKey != null;
  }

  boolean isCommodityWorkspaceActive() {
    return isCommodityDetailActive()
        || (assetFilter == AssetFilter.FUTURES
            && (navigation.current() == WorkspaceId.MARKETS
                || navigation.current() == WorkspaceId.INSTRUMENT));
  }

  Optional<ProductQuoteUiProvider.ProductQuoteV1> selectedCommodityQuote() {
    return Optional.ofNullable(selectedCommodityQuoteOrNull());
  }

  /** 返回缓存命中或按当前报价视图查到的所选商品；稳态不构造 Optional 或临时键。 */
  ProductQuoteUiProvider.ProductQuoteV1 selectedCommodityQuoteOrNull() {
    if (!productQuoteView.isPresent() || selectedCommodityKey == null) {
      return null;
    }
    ProductQuoteUiProvider.ProductQuoteUiViewV1 view = productQuoteView.get();
    if (selectedCommodityQuoteResolved
        && selectedCommodityQuoteView == view
        && Objects.equals(selectedCommodityQuoteKey, selectedCommodityKey)) {
      return selectedCommodityQuoteValue;
    }
    ProductQuoteUiProvider.ProductQuoteV1 found = null;
    for (ProductQuoteUiProvider.ProductQuoteV1 quote : view.quotes()) {
      if (commodityQuoteMatchesKey(quote, selectedCommodityKey)) {
        found = quote;
        break;
      }
    }
    selectedCommodityQuoteView = view;
    selectedCommodityQuoteKey = selectedCommodityKey;
    selectedCommodityQuoteValue = found;
    selectedCommodityQuoteResolved = true;
    return found;
  }

  /** 返回当前选中商品的 LONG 持仓；不把其他商品或其他账户的持仓混入票据。 */
  Optional<LiveRuntimeDomainAdapterV1.CommodityBookPositionV1> selectedCommodityPosition() {
    if (!commodityBook.isPresent() || selectedCommodityKey == null) {
      return Optional.empty();
    }
    for (LiveRuntimeDomainAdapterV1.CommodityBookPositionV1 position :
        commodityBook.get().positions()) {
      if (position.side() == LiveRuntimeDomainAdapterV1.CommodityPositionSideV1.LONG
          && position.quantity().units() > 0L
          && selectedCommodityKey.sourceModId().equals(position.contract().sourceModId())
          && selectedCommodityKey.commodityId().equals(position.contract().commodityId())) {
        return Optional.of(position);
      }
    }
    return Optional.empty();
  }

  long commodityQuantityOrZero() {
    try {
      return PLAYER_NUMERIC_INPUT.parseQuantity(commodityQuantityDraft);
    } catch (IllegalArgumentException failure) {
      return 0L;
    }
  }

  boolean isDividendWorkspaceActive() {
    return navigation.current() == WorkspaceId.COMPANY_RESEARCH && dividendUiProvider.isPresent();
  }

  String dividendUiFingerprint() {
    if (!dividendProjection.isPresent()) {
      return "empty/"
          + (dividendReadError == null ? "" : dividendReadError)
          + "/"
          + (pendingDividendClaimId == null ? "" : pendingDividendClaimId);
    }
    DividendUiPresenterV1.ProjectionV1 projection = dividendProjection.get();
    StringBuilder fingerprint = new StringBuilder(512);
    fingerprint
        .append(projection.state().name())
        .append('/')
        .append(dividendReadError == null ? "" : dividendReadError)
        .append('/')
        .append(pendingDividendClaimId == null ? "" : pendingDividendClaimId)
        .append('/')
        .append(dividendActionMessage == null ? "" : dividendActionMessage)
        .append('/')
        .append(dividendActionMessageError);
    for (DividendUiProvider.DividendActionUiV1 action : projection.actions()) {
      fingerprint
          .append("|a:")
          .append(action.actionId())
          .append('=')
          .append(action.status())
          .append(',')
          .append(action.payDay())
          .append(',')
          .append(action.quoteAvailable());
    }
    for (DividendUiProvider.DividendClaimUiV1 claim : projection.claims()) {
      fingerprint
          .append("|c:")
          .append(claim.claimId())
          .append('=')
          .append(claim.amountMinorUnits())
          .append(',')
          .append(claim.direction());
    }
    for (DividendUiProvider.DividendReceiptUiV1 receipt : projection.receipts()) {
      fingerprint
          .append("|r:")
          .append(receipt.claimId())
          .append('=')
          .append(receipt.status())
          .append(',')
          .append(receipt.remainingAmountMinorUnits());
    }
    for (DividendUiPresenterV1.PaymentViewV1 item : projection.paymentItems()) {
      fingerprint
          .append("|p:")
          .append(item.item().claimId())
          .append('=')
          .append(item.item().remainingAmountMinorUnits())
          .append(',')
          .append(item.canPay());
    }
    return fingerprint.toString();
  }

  Optional<DividendUiPresenterV1.PaymentViewV1> dividendPaymentView(String claimId) {
    if (claimId == null || !dividendProjection.isPresent()) {
      return Optional.empty();
    }
    for (DividendUiPresenterV1.PaymentViewV1 item : dividendProjection.get().paymentItems()) {
      if (claimId.equals(item.item().claimId()) && item.canPay()) {
        return Optional.of(item);
      }
    }
    return Optional.empty();
  }

  String dividendRejectedText(String reasonCode) {
    if ("NO_ACTIVE_RUNTIME".equals(reasonCode)) {
      return productLabel(
          "sxb.ui.dividend.empty.no_runtime", "No dividend runtime is active.", "当前没有运行中的分红系统。");
    }
    if ("DIVIDEND_SETTLE_FAILED".equals(reasonCode)) {
      return productLabel(
          "sxb.ui.dividend.reason.payment_failed",
          "The ledger reported a failed payment.",
          "账本返回支付失败。");
    }
    return productLabel(
        "sxb.ui.dividend.reason.not_pay_day", "Waiting for the payment day.", "等待支付日。");
  }

  String productQuoteFingerprint() {
    if (!productQuoteView.isPresent()) {
      return "empty/"
          + (selectedCommodityKey == null ? "" : selectedCommodityKey.identity())
          + "/"
          + (productQuoteReadError == null ? "" : productQuoteReadError);
    }
    ProductQuoteUiProvider.ProductQuoteUiViewV1 view = productQuoteView.get();
    StringBuilder fingerprint = new StringBuilder(512);
    fingerprint
        .append(view.authoritySequence())
        .append('/')
        .append(selectedCommodityKey == null ? "" : selectedCommodityKey.identity());
    for (ProductQuoteUiProvider.ProductQuoteV1 quote : view.quotes()) {
      fingerprint
          .append('|')
          .append(quote.sourceModId())
          .append('\u0000')
          .append(quote.commodityId())
          .append(':')
          .append(quote.gameDay())
          .append(',')
          .append(quote.tick())
          .append(',')
          .append(quote.bidRaw().isPresent() ? quote.bidRaw().getAsLong() : -1L)
          .append(',')
          .append(quote.askRaw().isPresent() ? quote.askRaw().getAsLong() : -1L)
          .append(',')
          .append(quote.midRaw())
          .append(',')
          .append(quote.marketCount());
    }
    for (ProductQuoteUiProvider.ProductDailyBarV1 bar : view.history()) {
      fingerprint
          .append("|h:")
          .append(bar.gameDay())
          .append(',')
          .append(bar.openRaw())
          .append(',')
          .append(bar.highRaw())
          .append(',')
          .append(bar.lowRaw())
          .append(',')
          .append(bar.closeRaw());
    }
    return fingerprint.toString();
  }

  String commodityBookFingerprint() {
    if (!commodityBook.isPresent()) {
      return "empty/"
          + (commodityBookIdentity == null ? "" : commodityBookIdentity)
          + "/"
          + (commodityBookReadError == null ? "" : commodityBookReadError);
    }
    LiveRuntimeDomainAdapterV1.CommodityBookViewV1 book = commodityBook.get();
    StringBuilder fingerprint = new StringBuilder(256);
    fingerprint
        .append(book.observation().sequence())
        .append('/')
        .append(commodityBookIdentity == null ? "" : commodityBookIdentity);
    for (LiveRuntimeDomainAdapterV1.CommodityBookPositionV1 position : book.positions()) {
      fingerprint
          .append('|')
          .append(position.contract().contractInstrumentId())
          .append(',')
          .append(position.side().name())
          .append(',')
          .append(position.quantity().units())
          .append(',')
          .append(position.entryPrice().raw())
          .append(',')
          .append(position.initialMargin().minorUnits())
          .append(',')
          .append(position.maintenanceMargin().minorUnits());
      if (position.lastMark().isPresent()) {
        fingerprint
            .append(',')
            .append(position.lastMark().get().gameDay())
            .append(',')
            .append(position.lastMark().get().price().raw())
            .append(',')
            .append(position.lastMark().get().unrealizedPnl().minorUnits());
      }
    }
    return fingerprint.toString();
  }

  String productLabel(String key, String englishFallback, String chineseFallback) {
    String fallback =
        localization.requestedLocale().toLowerCase(Locale.ROOT).startsWith("zh")
            ? chineseFallback
            : englishFallback;
    return label(key, fallback);
  }

  static boolean isCommodityChartPeriod(PriceChartPeriodV1 period) {
    return period == PriceChartPeriodV1.DAY
        || period == PriceChartPeriodV1.WEEK
        || period == PriceChartPeriodV1.MONTH
        || period == PriceChartPeriodV1.QUARTER
        || period == PriceChartPeriodV1.HALF_YEAR
        || period == PriceChartPeriodV1.YEAR;
  }

  static PriceChartPeriodV1 nextCommodityChartPeriod(PriceChartPeriodV1 current) {
    switch (current) {
      case DAY:
        return PriceChartPeriodV1.WEEK;
      case WEEK:
        return PriceChartPeriodV1.MONTH;
      case MONTH:
        return PriceChartPeriodV1.QUARTER;
      case QUARTER:
        return PriceChartPeriodV1.HALF_YEAR;
      case HALF_YEAR:
        return PriceChartPeriodV1.YEAR;
      case YEAR:
      default:
        return PriceChartPeriodV1.DAY;
    }
  }

  /** 从同一已提交快照经 Rust ABI77 派生或复用最多 20 条风险/市场/订单事件。 */
  RiskEventTimelineViewV1 riskTimeline(CommittedSnapshotV1 snapshot) {
    if (snapshot == riskTimelineSnapshot && riskTimelineCache != null) {
      return riskTimelineCache;
    }
    RiskEventTimelineViewV1 projected =
        StarsectorRiskEventTimelineProjectionV1.INSTANCE.project(
            snapshot, RISK_TIMELINE_MAX_EVENTS);
    riskTimelineSnapshot = snapshot;
    riskTimelineCache = projected;
    return projected;
  }

  /** 当前权威风险状态或明确不可用原因；普通界面只返回本地化玩家文案。 */
  String currentRiskStateCode(CommittedSnapshotV1 snapshot) {
    return riskStateText(snapshot);
  }

  /** 生成本地选择与产品视图指纹；不变运行时数据由快照引用单独比较。 */
  String workstationDataFingerprint() {
    StringBuilder fingerprint =
        new StringBuilder(1024)
            .append(isRuntimeViewStale() ? '1' : '0')
            .append('/')
            .append(navigation.current().id())
            .append('/')
            .append(selectedInstrumentId)
            .append('/')
            .append(selectedCatalogCompanyId == null ? "" : selectedCatalogCompanyId)
            .append('/')
            .append(assetFilter.name())
            .append('/')
            .append(marketSort.name())
            .append('/')
            .append(marketGroupByFaction)
            .append('/')
            .append(marketPerformancePeriod.name())
            .append('/')
            .append(marketPage)
            .append('/')
            .append(marketScreenerMode.name())
            .append('/')
            .append(marketScreenerPage)
            .append('/')
            .append(marketSectorFilter == null ? "" : marketSectorFilter)
            .append('/')
            .append(companySearchState.query())
            .append('/')
            .append(companyFactionFilterId == null ? "" : companyFactionFilterId)
            .append('/')
            .append(companyIndustryFilterId == null ? "" : companyIndustryFilterId)
            .append('/')
            .append(companyStatusFilter == null ? "" : companyStatusFilter.name())
            .append('/')
            .append(companyListPage)
            .append('/')
            .append(companyResearchSection.name())
            .append('/')
            .append(companyNewsPage)
            .append('/')
            .append(orderFilter.name())
            .append('/')
            .append(terminalOrderHistory)
            .append('/')
            .append(selectedOrderId == null ? "" : selectedOrderId)
            .append('/')
            .append(accountActivityMode.name())
            .append('/')
            .append(accountActivityPage)
            .append('/')
            .append(selectedCommodityKey == null ? "" : selectedCommodityKey.identity())
            .append('/')
            .append(productQuoteFingerprint())
            .append('/')
            .append(commodityBookFingerprint())
            .append('/')
            .append(
                navigation.current() == WorkspaceId.COMPANY_RESEARCH
                    ? dividendUiFingerprint()
                    : "inactive")
            .append('/')
            .append(ticketSide.name())
            .append('/')
            .append(ticketFinancing.name())
            .append('/')
            .append(ticketMode.name())
            .append('/')
            .append(orderTimeInForce.name())
            .append('/')
            .append(orderQuantityDraft)
            .append('/')
            .append(orderPriceDraft)
            .append('/')
            .append(ticketAutoBatch)
            .append('/')
            .append(ticketCloseMode)
            .append('/')
            .append(ticketMarginLeverage.halfUnits())
            .append('/')
            .append(positionClosePercentageDraft)
            .append('/')
            .append(chartMode.name())
            .append('/')
            .append(chartPeriod.name())
            .append('/')
            .append(chartIndicator.name())
            .append('/')
            .append(chartVolumeVisible ? '1' : '0')
            .append('/')
            .append(chartViewport.startIndex())
            .append(':')
            .append(chartViewport.endExclusive())
            .append(':')
            .append(chartViewport.totalPoints())
            .append('/');
    for (String instrumentId : watchlistInstrumentIds) {
      fingerprint.append(instrumentId).append(',');
    }
    return fingerprint
        .append('/')
        .append(feedback == null ? "" : feedback)
        .append('/')
        .append(feedbackError ? '1' : '0')
        .toString();
  }

  /** 返回行情行的名称列内容；涨跌列由独立 Label 固定在共享像素列。 */
  String marketWatchNameText(String instrumentId) {
    String prefix =
        (instrumentId.equals(selectedInstrumentId) ? "> " : "")
            + (marketGroupByFaction ? marketFactionGroupMarker(instrumentId) + " " : "");
    return prefix + compactInstrumentName(instrumentDisplayName(instrumentId), 10);
  }

  /** 返回行情行的周期涨跌文本；无真实参考价时明确显示不可用。 */
  String marketWatchChangeText(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    ViewV1 summary = marketReturnSummary(snapshot, instrumentId, market);
    switch (summary.status()) {
      case AVAILABLE:
        return priceChangePercent(
            Price.ofRaw(summary.referencePriceRaw()), Price.ofRaw(summary.displayPriceRaw()));
      case INSUFFICIENT_HISTORY:
        return label("sxb.ui.market.return.pending", "待历史");
      case HISTORY_UNAVAILABLE:
        return label("sxb.ui.market.return.failed", "读取失败");
      default:
        throw new AssertionError("unreachable market return status");
    }
  }

  String marketFactionGroupMarker(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return "";
    }
    String faction = compactInstrumentName(factionDisplayName(company.identity().factionId()), 3);
    return faction.isEmpty() ? "" : "[" + faction + "]";
  }

  /** 返回所选周期收益；所有周期统一使用当前展示价和滚动/短历史回退参考价。 */
  ViewV1 marketReturnSummary(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    if (marketPerformancePeriod == MarketPerformancePeriodV1.WEEK) {
      return weeklyMarketSummary(snapshot, instrumentId, market);
    }
    return periodReturnSummary(snapshot, instrumentId, market);
  }

  /** 周收益与其余周期共享同一投影，不再等待两个完整交易周。 */
  ViewV1 weeklyMarketSummary(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    return periodReturnSummary(snapshot, instrumentId, market);
  }

  ViewV1 periodReturnSummary(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    long dayId = market.snapshot().dayId();
    TradingRuntimeSessionV1 runtime = displayRuntimeSession().orElse(null);
    if (periodReturnCachePeriod != marketPerformancePeriod
        || periodReturnCacheRuntime != runtime
        || periodReturnCacheDay != dayId) {
      periodReturnCachePeriod = marketPerformancePeriod;
      periodReturnCacheRuntime = runtime;
      periodReturnCacheDay = dayId;
      periodReturnSummaries = new LinkedHashMap<String, ViewV1>();
    }
    ViewV1 cached = periodReturnSummaries.get(instrumentId);
    if (cached != null) {
      return cached;
    }
    StarsectorMarketPerformancePeriodProjectionV1.ProfileV1 periodProfile =
        MARKET_PERFORMANCE_PERIOD_PROJECTION.profile(marketPerformancePeriod);
    long displayPrice = market.snapshot().cleanMark().raw();
    Optional<List<CommittedPriceSampleV1>> history =
        readPriceHistoryResult(instrumentId, periodProfile.historySampleLimit());
    if (!history.isPresent()) {
      ViewV1 failed = MARKET_RETURN_PRESENTATION_PROJECTION.historyUnavailable(displayPrice);
      periodReturnSummaries.put(instrumentId, failed);
      return failed;
    }
    OptionalLong reference =
        periodReturnProjection.referencePriceRaw(
            history.get(), dayId, periodProfile.lookbackDays());
    ViewV1 summary =
        reference.isPresent() && reference.getAsLong() > 0L
            ? MARKET_RETURN_PRESENTATION_PROJECTION.available(displayPrice, reference.getAsLong())
            : MARKET_RETURN_PRESENTATION_PROJECTION.insufficientHistory(displayPrice);
    periodReturnSummaries.put(instrumentId, summary);
    return summary;
  }

  /** 仅用当前游戏日从 tick 0 开始的已提交样本计算真实开盘涨跌。 */
  ViewV1 currentSessionReturnSummary(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    long displayPrice = market.snapshot().cleanMark().raw();
    long currentDay = market.snapshot().dayId();
    long earliestTick = Long.MAX_VALUE;
    long openPrice = -1L;
    for (CommittedPriceSampleV1 sample : committedPriceHistory(snapshot, instrumentId)) {
      if (sample.dayId() == currentDay && sample.tick() < earliestTick) {
        earliestTick = sample.tick();
        openPrice = sample.price().raw();
      }
    }
    return earliestTick == 0L && openPrice > 0L
        ? MARKET_RETURN_PRESENTATION_PROJECTION.available(displayPrice, openPrice)
        : MARKET_RETURN_PRESENTATION_PROJECTION.insufficientHistory(displayPrice);
  }

  List<CommittedPriceSampleV1> readPriceHistoryDirect(String instrumentId) {
    Optional<CommittedSnapshotV1> displayed = displaySnapshot();
    if (!displayed.isPresent()) {
      directPriceHistorySnapshot = null;
      directPriceHistoryInstrumentId = null;
      directPriceHistoryCache = Collections.emptyList();
      return directPriceHistoryCache;
    }
    CommittedSnapshotV1 snapshot = displayed.get();
    if (snapshot == directPriceHistorySnapshot
        && instrumentId.equals(directPriceHistoryInstrumentId)) {
      return directPriceHistoryCache;
    }
    int ticksPerDay =
        selectedMarket(snapshot).map(market -> market.dayState().ticksPerDay()).orElse(2);
    int maximumSamples = Math.max(2, Math.min(256, ticksPerDay));
    directPriceHistorySnapshot = snapshot;
    directPriceHistoryInstrumentId = instrumentId;
    directPriceHistoryCache =
        readPriceHistoryResult(instrumentId, maximumSamples)
            .orElse(Collections.<CommittedPriceSampleV1>emptyList());
    return directPriceHistoryCache;
  }

  Optional<List<CommittedPriceSampleV1>> readPriceHistoryResult(
      String instrumentId, int maximumSamples) {
    Optional<TradingRuntimeSessionV1> runtime = displayRuntimeSession();
    if (!runtime.isPresent()) {
      return Optional.empty();
    }
    try {
      return Optional.of(
          runtime
              .get()
              .readPriceHistory(
                  instrumentId,
                  Math.max(
                      1,
                      Math.min(
                          maximumSamples,
                          TradingRuntimeSessionV1.MAX_PRICE_HISTORY_PAGE_SAMPLES))));
    } catch (RuntimeException | LinkageError failure) {
      return Optional.empty();
    }
  }

  static String compactInstrumentName(String value, int maximumCodePoints) {
    String text = value == null ? "" : value.trim();
    int length = text.codePointCount(0, text.length());
    if (length <= maximumCodePoints) {
      return text;
    }
    int end = text.offsetByCodePoints(0, Math.max(1, maximumCodePoints - 1));
    return text.substring(0, end) + "…";
  }

  boolean committedRuntimeChanged() {
    try {
      Optional<? extends TradingRuntimeSessionV1> runtime = runtimeProvider.read();
      if (!runtime.isPresent()) {
        committedRuntimeRevision = null;
        return runtimeSnapshot.isPresent();
      }
      if (runtime.get() instanceof TradingRuntimeRevisionPortV1) {
        String latest =
            ((TradingRuntimeRevisionPortV1) runtime.get())
                .committedRevisionKey(StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID);
        boolean changed =
            !runtimeSnapshot.isPresent() || !Objects.equals(committedRuntimeRevision, latest);
        committedRuntimeRevision = latest;
        return changed;
      }
      committedRuntimeRevision = null;
      CommittedSnapshotV1 latest =
          runtime.get().readSnapshot(StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID);
      return !runtimeSnapshot.isPresent() || !latest.equals(runtimeSnapshot.get());
    } catch (RuntimeException | LinkageError failure) {
      // 读取失败必须进入可见错误状态，不能因为“没有变化”继续显示旧数据。
      return true;
    }
  }

  void logRuntimeDataChange(CommittedSnapshotV1 before, CommittedSnapshotV1 after) {
    if (after == null) {
      if (lastLoggedSnapshotSummary == null) {
        lastLoggedSnapshotSummary = "unavailable";
        logUiWarning("runtimeSnapshot unavailable", null);
      }
      return;
    }
    String summary = runtimeSnapshotSummary(after);
    if (Objects.equals(before, after) || summary.equals(lastLoggedSnapshotSummary)) {
      return;
    }
    lastLoggedSnapshotSummary = summary;
    logUiSummary("snapshot " + runtimeSnapshotSummary(before) + " -> " + summary);
    if (allMarksAreFallbackUnit(after)) {
      uiRuntimeLog.flush();
      TerminalUiDiagnosticBundle.capture(
          campaignDiagnostics,
          "ALL_MARKS_ONE",
          "all committed marks are 10000 raw with multiple markets",
          after,
          uiRuntimeLog.recentLines());
    }
    if (displaySettings.uiLoggingDetailed()) {
      logUiDetailed(
          "snapshotCounts markets="
              + after.markets().size()
              + " positions="
              + after.positionLots().size()
              + " orders="
              + after.activeOrders().size()
              + " fills="
              + after.account().recentFills().size());
    }
  }

  static boolean allMarksAreFallbackUnit(CommittedSnapshotV1 snapshot) {
    if (snapshot.markets().size() <= 1) {
      return false;
    }
    for (FillStagedCommitMarketStateV1 state : snapshot.markets().values()) {
      if (state.snapshot().cleanMark().raw() != 10_000L) {
        return false;
      }
    }
    return true;
  }

  String runtimeSnapshotSummary(CommittedSnapshotV1 snapshot) {
    if (snapshot == null) {
      return "none";
    }
    StringBuilder result = new StringBuilder();
    result.append("generation=").append(snapshot.observation().generationId().value());
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(snapshot);
    if (!market.isPresent()) {
      return result.append(" market=none").toString();
    }
    FillStagedCommitMarketStateV1 state = market.get();
    String instrumentId = state.snapshot().instrumentId();
    return result
        .append(" instrument=")
        .append(instrumentSectorCode(instrumentId))
        .append(" tick=")
        .append(state.snapshot().tick())
        .append(" mark=")
        .append(priceText(state.snapshot().cleanMark()))
        .append(" bid=")
        .append(priceText(state.snapshot().bid()))
        .append(" ask=")
        .append(priceText(state.snapshot().ask()))
        .append(" points=")
        .append(snapshot.recentCleanMarks(instrumentId).size())
        .append(" positions=")
        .append(snapshot.positionLots().size())
        .append(" orders=")
        .append(snapshot.activeOrders().size())
        .append(" fills=")
        .append(snapshot.account().recentFills().size())
        .toString();
  }

  boolean campaignTimePaused() {
    if (campaignPauseIntent != null) {
      return campaignPauseIntent.paused();
    }
    return Global.getSector() != null && Global.getSector().isPaused();
  }

  String campaignTimeControlLabel() {
    return campaignTimePaused()
        ? label("sxb.ui.workstation.resume", "Resume")
        : label("sxb.ui.workstation.pause", "Pause");
  }

  boolean economySnapshotVisible() {
    return !stockOnlyProductScope
        || navigation.current() == WorkspaceId.COMPANY_RESEARCH
        || navigation.current() == WorkspaceId.DIAGNOSTICS;
  }

  String companyCatalogMigrationFailureText(CompanyCatalogMigrationUiPort.FailureV1 failure) {
    switch (failure) {
      case NOT_PENDING:
        return label("sxb.ui.company_migration.failure_not_pending", "当前没有待确认迁移；没有写入新的存档代次。");
      case PLAN_CHANGED:
        return label(
            "sxb.ui.company_migration.failure_plan_changed", "预览后存档或目录已变化；本次未执行。请重新检查后再确认。");
      case CATALOG_ENTRY_MISSING:
        return label("sxb.ui.company_migration.missing_detail", "未执行迁移。请启用所需 Mod 或恢复公司目录后重新检查。");
      case SEALED_ARCHIVE:
        return label(
            "sxb.ui.company_migration.sealed_detail",
            "该存档已写入 sealed MARKET v5 且仍含旧身份；缺少可重建历史证据时不允许改写。");
      case UNSUPPORTED_SOURCE:
        return label("sxb.ui.company_migration.unsupported_detail", "当前来源版本不在可迁移范围内，未执行任何写入。");
      case RUNTIME_ACTIVE:
        return label(
            "sxb.ui.company_migration.failure_runtime_active", "当前仍有活动交易会话，无法覆盖确认；请保存并重新读档后再检查。");
      case SAVE_NOT_CONFIRMED:
        return label(
            "sxb.ui.company_migration.failure_save_not_confirmed",
            "保存契约未确认，本次迁移未发布；旧代次保持不变。请重新检查或读档后重试。");
      case RUNTIME_NOT_RESTORED:
        return label(
            "sxb.ui.company_migration.runtime_pending_detail", "新存档代次已确认；请重新打开终端或重新读档后再交易。");
      case APPLY_FAILED:
        return label("sxb.ui.company_migration.failure_apply", "迁移写入失败，未发布半成品；旧代次保持不变。请查看诊断日志后重试。");
      case UNAVAILABLE:
        return label(
            "sxb.ui.company_migration.failure_unavailable", "当前无法读取或确认迁移；未修改存档。请重新打开终端后再试。");
      case NONE:
      default:
        return "";
    }
  }

  static CompanyCatalogMigrationUiPort.PreviewV1 unavailableCompanyCatalogMigrationPreviewView() {
    return new CompanyCatalogMigrationUiPort.PreviewV1(
        CompanyCatalogMigrationUiPort.StateV1.UNAVAILABLE,
        CompanyCatalogMigrationUiPort.BlockReasonV1.NONE,
        "",
        0,
        0,
        0,
        0,
        0,
        java.util.Collections.<CompanyCatalogMigrationUiPort.TargetCompanyV1>emptyList());
  }

  List<SectorBreadthAccumulator> sectorBreadthRows(CommittedSnapshotV1 current) {
    Map<String, SectorBreadthAccumulator> sectors = new TreeMap<String, SectorBreadthAccumulator>();
    for (Map.Entry<String, FillStagedCommitMarketStateV1> entry : current.markets().entrySet()) {
      String sector = instrumentSectorName(entry.getKey());
      SectorBreadthAccumulator accumulator = sectors.get(sector);
      if (accumulator == null) {
        accumulator = new SectorBreadthAccumulator(sector);
        sectors.put(sector, accumulator);
      }
      ViewV1 summary = marketReturnSummary(current, entry.getKey(), entry.getValue());
      if (!summary.available() || summary.referencePriceRaw() <= 0L) {
        Optional<Price> previous = current.previousCleanMark(entry.getKey());
        long displayPrice = entry.getValue().snapshot().cleanMark().raw();
        if (!previous.isPresent() || previous.get().raw() <= 0L || displayPrice <= 0L) {
          continue;
        }
        try {
          accumulator.add(displayPrice - previous.get().raw(), previous.get().raw());
        } catch (ArithmeticException ignored) {
          // 单标的溢出不能拖垮整个行业摘要。
        }
        continue;
      }
      try {
        accumulator.add(
            summary.displayPriceRaw() - summary.referencePriceRaw(), summary.referencePriceRaw());
      } catch (ArithmeticException ignored) {
        // 单个标的溢出时保留行业行，但不把溢出值混入加权涨跌。
      }
    }
    return Collections.unmodifiableList(new ArrayList<SectorBreadthAccumulator>(sectors.values()));
  }

  List<String> sectorBreadthTickerPages(CommittedSnapshotV1 snapshot) {
    List<SectorBreadthAccumulator> rows = sectorBreadthRows(snapshot);
    if (rows.isEmpty()) {
      return Collections.emptyList();
    }
    List<String> items = new ArrayList<String>(rows.size());
    for (SectorBreadthAccumulator row : rows) {
      items.add(sectorBreadthItem(row));
    }
    // 布局阶段按头部实际可用宽度整项换行；一页展示全部行业，避免持续轮播看不出全貌。
    return Collections.singletonList(TradingNavigationViewV1.joinStatusItems(items));
  }

  static String sectorBreadthItem(SectorBreadthAccumulator sector) {
    return sector.name
        + " "
        + (sector.hasChange()
            ? String.format(Locale.ROOT, "%+.2f%%", sector.average() * 100d)
            : "--");
  }

  List<String> companyInstrumentIds(CommittedSnapshotV1 current) {
    List<String> result = new ArrayList<String>();
    Set<String> held = heldInstrumentIds(current);
    for (String instrumentId : current.markets().keySet()) {
      CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
      if (company == null) {
        continue;
      }
      if (!isCatalogBackedInstrument(instrumentId) && !held.contains(instrumentId)) {
        continue;
      }
      if (companyFactionFilterId != null
          && !companyFactionFilterId.equals(company.identity().factionId())) {
        continue;
      }
      if (companyIndustryFilterId != null
          && !companyIndustryFilterId.equals(company.identity().normalizedSector())) {
        continue;
      }
      if (companyStatusFilter != null && companyStatusFilter != company.instrumentLifecycle()) {
        continue;
      }
      String query = companySearchState.query().trim();
      if (!query.isEmpty()) {
        String haystack =
            (instrumentDisplayName(instrumentId)
                    + " "
                    + factionDisplayName(company.identity().factionId())
                    + " "
                    + sectorDisplayName(company.identity().normalizedSector()))
                .toLowerCase(Locale.ROOT);
        if (!haystack.contains(query.toLowerCase(Locale.ROOT))) {
          continue;
        }
      }
      result.add(instrumentId);
    }
    Collections.sort(
        result,
        new Comparator<String>() {

          @Override
          public int compare(String left, String right) {
            int byName =
                instrumentDisplayName(left).compareToIgnoreCase(instrumentDisplayName(right));
            return byName != 0 ? byName : left.compareTo(right);
          }
        });
    return result;
  }

  List<String> companySelectionKeys(CommittedSnapshotV1 current) {
    List<String> result = new ArrayList<String>();
    for (String instrumentId : companyInstrumentIds(current)) {
      result.add(companyInstrumentSelectionKey(instrumentId));
    }
    for (CompanyCatalogEntryV1 entry : companyCatalogCandidates(current)) {
      result.add(companyCatalogSelectionKey(entry.companyId()));
    }
    return result;
  }

  List<CompanyCatalogEntryV1> companyCatalogCandidates(CommittedSnapshotV1 current) {
    if (companyStatusFilter != null) {
      return Collections.emptyList();
    }
    List<CompanyIdentityV1> identities = new ArrayList<CompanyIdentityV1>();
    for (String instrumentId : current.markets().keySet()) {
      CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
      if (company != null) {
        identities.add(company.identity());
      }
    }
    List<CompanyCatalogEntryV1> candidates =
        StarsectorCompanyCatalogCandidateProjectionV1.INSTANCE.project(companyCatalog, identities);
    Set<String> visibleFactions = new TreeSet<String>();
    for (CompanyIdentityV1 identity : identities) {
      visibleFactions.add(identity.factionId().toLowerCase(Locale.ROOT));
    }
    if (businessTitleSnapshot != null) {
      // 玩家势力目录条目使用稳定派系键 player；不能依赖本地化后的势力显示名恰好出现在表中。
      visibleFactions.add("player");
      for (Map.Entry<String, String> faction :
          businessTitleSnapshot.factionNamesById().entrySet()) {
        visibleFactions.add(faction.getKey().toLowerCase(Locale.ROOT));
      }
    }
    String query = companySearchState.query().trim();
    List<CompanyCatalogEntryV1> filtered = new ArrayList<CompanyCatalogEntryV1>();
    for (CompanyCatalogEntryV1 entry : candidates) {
      if (!visibleFactions.contains(entry.factionId().toLowerCase(Locale.ROOT))) {
        continue;
      }
      if (companyFactionFilterId != null
          && !companyFactionFilterId.equalsIgnoreCase(entry.factionId())) {
        continue;
      }
      if (companyIndustryFilterId != null
          && !CompanyCategoryResolverV1.resolve(companyIndustryFilterId)
              .equalsIgnoreCase(entry.categoryId())) {
        continue;
      }
      String displayName = catalogCompanyDisplayName(entry, localization.requestedLocale());
      if (!query.isEmpty()) {
        String haystack =
            (displayName
                    + " "
                    + factionDisplayName(entry.factionId())
                    + " "
                    + companyCategoryDisplayName(entry.categoryId()))
                .toLowerCase(Locale.ROOT);
        if (!haystack.contains(query.toLowerCase(Locale.ROOT))) {
          continue;
        }
      }
      filtered.add(entry);
    }
    Collections.sort(
        filtered,
        Comparator.comparing(
                (CompanyCatalogEntryV1 entry) ->
                    catalogCompanyDisplayName(entry, localization.requestedLocale()),
                String.CASE_INSENSITIVE_ORDER)
            .thenComparing(CompanyCatalogEntryV1::companyId));
    return filtered;
  }

  Optional<CompanyCatalogEntryV1> selectedCatalogCompanyEntry() {
    return selectedCatalogCompanyId == null
        ? Optional.<CompanyCatalogEntryV1>empty()
        : companyCatalog.findByCompanyId(selectedCatalogCompanyId);
  }

  String catalogCompanyDisplayName(CompanyCatalogEntryV1 entry, String locale) {
    return companyDisplayNames.resolve(entry.companyId(), locale, entry.displayName(locale));
  }

  static String companyInstrumentSelectionKey(String instrumentId) {
    return "instrument:" + instrumentId;
  }

  static String companyCatalogSelectionKey(String companyId) {
    return "catalog:" + companyId;
  }

  static boolean companySelectionIsActive(
      String key, String selectedInstrumentId, String selectedCatalogCompanyId) {
    if (key.startsWith("instrument:")) {
      return selectedCatalogCompanyId == null
          && key.substring("instrument:".length()).equals(selectedInstrumentId);
    }
    return key.substring("catalog:".length()).equals(selectedCatalogCompanyId);
  }

  String companySelectionStatusText(String key) {
    if (key.startsWith("instrument:")) {
      CompanyLifecycleStateV1 state =
          companyForInstrumentPresentation(key.substring("instrument:".length()));
      return state == null ? "" : companyLifecycleShortText(state.instrumentLifecycle());
    }
    String companyId = key.substring("catalog:".length());
    return companyCatalog
        .findByCompanyId(companyId)
        .map(this::catalogCompanyShortStatusText)
        .orElse(productLabel("sxb.ui.company.catalog_not_listed", "未上市", "未上市"));
  }

  String companyLifecycleShortText(InstrumentLifecycle lifecycle) {
    switch (lifecycle) {
      case ACTIVE:
        return productLabel("sxb.ui.company.lifecycle.active_short", "上市", "上市");
      case SUSPENDED:
        return productLabel("sxb.ui.company.lifecycle.suspended_short", "停牌", "停牌");
      case DELIST_PENDING:
        return productLabel("sxb.ui.company.lifecycle.delisting_short", "退市", "退市");
      case SETTLED:
        return productLabel("sxb.ui.company.lifecycle.settled_short", "结算", "结算");
      default:
        throw new AssertionError("unreachable company lifecycle");
    }
  }

  /** 公司研究页的势力筛选值只来自当前已提交公司。 */
  List<String> companyFactionFilterIds(CommittedSnapshotV1 snapshot) {
    TreeSet<String> ids = new TreeSet<String>();
    List<CompanyIdentityV1> identities = new ArrayList<CompanyIdentityV1>();
    for (String instrumentId : snapshot.markets().keySet()) {
      CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
      if (company != null) {
        ids.add(company.identity().factionId());
        identities.add(company.identity());
      }
    }
    for (CompanyCatalogEntryV1 entry :
        StarsectorCompanyCatalogCandidateProjectionV1.INSTANCE.project(
            companyCatalog, identities)) {
      ids.add(entry.factionId());
    }
    List<String> result = new ArrayList<String>(ids);
    Collections.sort(
        result,
        (left, right) -> {
          int byName = factionDisplayName(left).compareToIgnoreCase(factionDisplayName(right));
          return byName != 0 ? byName : left.compareTo(right);
        });
    return result;
  }

  /** 公司研究页的行业筛选值与行情页状态分离。 */
  List<String> companyIndustryFilterIds(CommittedSnapshotV1 snapshot) {
    TreeSet<String> ids = new TreeSet<String>();
    for (String instrumentId : snapshot.markets().keySet()) {
      CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
      if (company != null) {
        ids.add(company.identity().normalizedSector());
      }
    }
    List<String> result = new ArrayList<String>(ids);
    Collections.sort(
        result,
        (left, right) -> {
          int byName = sectorDisplayName(left).compareToIgnoreCase(sectorDisplayName(right));
          return byName != 0 ? byName : left.compareTo(right);
        });
    return result;
  }

  String companyFactionFilterButtonText() {
    return productLabel("sxb.ui.market.filter.faction", "FAC", "势力")
        + (companyFactionFilterId == null ? "" : "*");
  }

  String companyIndustryFilterButtonText() {
    return productLabel("sxb.ui.market.filter.industry", "IND", "行业")
        + (companyIndustryFilterId == null ? "" : "*");
  }

  String companyStatusFilterButtonText() {
    return productLabel("sxb.ui.company.lifecycle_status", "STATUS", "状态")
        + (companyStatusFilter == null ? "" : "*");
  }

  String companyFilterSummary() {
    List<String> parts = new ArrayList<String>();
    if (!companySearchState.query().trim().isEmpty()) {
      parts.add(companySearchState.query().trim());
    }
    if (companyFactionFilterId != null) {
      parts.add(
          productLabel("sxb.ui.market.filter.faction", "FAC", "势力")
              + " "
              + factionDisplayName(companyFactionFilterId));
    }
    if (companyIndustryFilterId != null) {
      parts.add(
          productLabel("sxb.ui.market.filter.industry", "IND", "行业")
              + " "
              + sectorDisplayName(companyIndustryFilterId));
    }
    if (companyStatusFilter != null) {
      parts.add(
          productLabel("sxb.ui.company.lifecycle_status", "STATUS", "状态")
              + " "
              + companyLifecycleText(companyStatusFilter));
    }
    return String.join(" / ", parts);
  }

  boolean companyFiltersActive() {
    return !companySearchState.query().trim().isEmpty()
        || companyFactionFilterId != null
        || companyIndustryFilterId != null
        || companyStatusFilter != null;
  }

  int marketScreenerPageCount(CommittedSnapshotV1 snapshot, int viewWidth, int viewHeight) {
    List<String> universe = sortedMarketIdsForActiveFilter(snapshot);
    if (marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST) {
      int size = marketScreenerFilteredIds(universe).size();
      int capacity = MarketScreenerViewV1.listPageCapacity(viewHeight);
      return Math.max(1, (size + Math.max(1, capacity) - 1) / Math.max(1, capacity));
    }
    int sectors = marketSectorAggregates(snapshot, universe).size();
    int capacity = MarketScreenerViewV1.heatmapPageCapacity(viewWidth, viewHeight);
    return Math.max(1, (sectors + Math.max(1, capacity) - 1) / Math.max(1, capacity));
  }

  List<String> marketScreenerFilteredIds(List<String> universe) {
    if (marketSectorFilter == null) {
      return universe;
    }
    List<String> result = new ArrayList<String>();
    for (String instrumentId : universe) {
      if (marketSectorFilter.equals(instrumentSectorKey(instrumentId))) {
        result.add(instrumentId);
      }
    }
    return result;
  }

  List<MarketScreenerContentV1.RowV1> marketScreenerRows(
      CommittedSnapshotV1 snapshot, List<String> ids) {
    if (ids.isEmpty()) {
      return Collections.emptyList();
    }
    Set<String> held = heldInstrumentIds(snapshot);
    Set<String> ordered = activeOrderInstrumentIds(snapshot);
    List<MarketScreenerContentV1.RowV1> rows =
        new ArrayList<MarketScreenerContentV1.RowV1>(ids.size());
    for (String instrumentId : ids) {
      FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
      CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
      String name = instrumentDisplayName(instrumentId);
      String sector = instrumentSectorName(instrumentId);
      if (market == null) {
        rows.add(
            new MarketScreenerContentV1.RowV1(
                instrumentId,
                Arrays.asList(
                    name, sector, "-", label("sxb.ui.market.return.failed", "读取失败"), "-", "-"),
                MarketScreenerContentV1.ToneV1.MUTED));
        continue;
      }
      ViewV1 summary = marketReturnSummary(snapshot, instrumentId, market);
      String status = instrumentStatusText(market.instrumentStatus());
      if (held.contains(instrumentId)) {
        status += " · " + label("sxb.ui.asset.positions", "持仓");
      }
      if (ordered.contains(instrumentId)) {
        status += " · " + label("sxb.ui.orders.section", "委托");
      }
      rows.add(
          new MarketScreenerContentV1.RowV1(
              instrumentId,
              Arrays.asList(
                  name,
                  sector,
                  priceText(market.snapshot().cleanMark()),
                  marketReturnText(summary),
                  company == null ? "-" : companyMarketCapText(instrumentId, market),
                  status),
              marketReturnScreenerTone(summary)));
    }
    return rows;
  }

  List<MarketSectorAggregate> marketSectorAggregates(
      CommittedSnapshotV1 snapshot, List<String> ids) {
    Map<String, MarketSectorAggregate> bySector =
        new LinkedHashMap<String, MarketSectorAggregate>();
    for (String instrumentId : ids) {
      String sectorId = instrumentSectorKey(instrumentId);
      MarketSectorAggregate aggregate = bySector.get(sectorId);
      if (aggregate == null) {
        aggregate = new MarketSectorAggregate(sectorId, marketSectorDisplayName(sectorId));
        bySector.put(sectorId, aggregate);
      }
      FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
      aggregate.addMember(
          instrumentId,
          market == null ? null : marketReturnSummary(snapshot, instrumentId, market));
    }
    List<MarketSectorAggregate> result = new ArrayList<MarketSectorAggregate>(bySector.values());
    Collections.sort(result, new MarketSectorAggregateComparator());
    return result;
  }

  List<MarketScreenerContentV1.HeatmapTileV1> marketSectorHeatTiles(
      List<MarketSectorAggregate> aggregates) {
    List<MarketScreenerContentV1.HeatmapTileV1> tiles =
        new ArrayList<MarketScreenerContentV1.HeatmapTileV1>(aggregates.size());
    for (MarketSectorAggregate aggregate : aggregates) {
      tiles.add(
          new MarketScreenerContentV1.HeatmapTileV1(
              aggregate.sectorId,
              aggregate.name,
              aggregate.returnText(),
              aggregate.breadthText(),
              aggregate.leaderText(),
              aggregate.tone(),
              aggregate.intensity(),
              aggregate.sectorId.equals(marketSectorFilter)));
    }
    return tiles;
  }

  List<MarketScreenerContentV1.RowV1> marketSectorRankingRows(
      List<MarketSectorAggregate> aggregates) {
    List<MarketScreenerContentV1.RowV1> rows =
        new ArrayList<MarketScreenerContentV1.RowV1>(aggregates.size());
    for (MarketSectorAggregate aggregate : aggregates) {
      rows.add(
          new MarketScreenerContentV1.RowV1(
              "sector:" + aggregate.sectorId,
              Arrays.asList(
                  aggregate.name,
                  aggregate.returnText(),
                  aggregate.breadthText(),
                  aggregate.leaderText()),
              aggregate.tone()));
    }
    return rows;
  }

  static ReadOnlyDataContentV1.ToneV1 marketReturnContentTone(ViewV1 summary) {
    if (!summary.available()) {
      return ReadOnlyDataContentV1.ToneV1.MUTED;
    }
    long change = summary.changePpm();
    return change > 0L
        ? ReadOnlyDataContentV1.ToneV1.POSITIVE
        : change < 0L ? ReadOnlyDataContentV1.ToneV1.NEGATIVE : ReadOnlyDataContentV1.ToneV1.TEXT;
  }

  static MarketScreenerContentV1.ToneV1 marketReturnScreenerTone(ViewV1 summary) {
    if (!summary.available()) {
      return MarketScreenerContentV1.ToneV1.MUTED;
    }
    long change = summary.changePpm();
    return change > 0L
        ? MarketScreenerContentV1.ToneV1.POSITIVE
        : change < 0L
            ? MarketScreenerContentV1.ToneV1.NEGATIVE
            : MarketScreenerContentV1.ToneV1.TEXT;
  }

  /** 商品列表中只显示名称、真实报价时点和参与市场数。 */
  String commodityMarketRowText(ProductQuoteUiProvider.ProductQuoteV1 quote) {
    return String.format(
        Locale.ROOT,
        "%-14s %9s %8s %8s %8s %5d",
        shortenedProductName(quote.key(), 14),
        commodityTickText(quote.gameDay(), quote.tick()),
        optionalPriceText(quote.bidRaw()),
        optionalPriceText(quote.askRaw()),
        priceText(Price.ofRaw(quote.midRaw())),
        quote.marketCount());
  }

  String shortenedProductName(ProductQuoteUiProvider.ProductQuoteKeyV1 key, int maximum) {
    return compactInstrumentName(commodityDisplayName(key), maximum);
  }

  String commodityDisplayName(ProductQuoteUiProvider.ProductQuoteKeyV1 key) {
    rebuildProductDisplayNames();
    String name = productDisplayNames.get(key.identity());
    return name == null || name.trim().isEmpty() ? key.commodityId() : name;
  }

  /** 商品名称来自同一公开 EconomyAPI 快照；缺失时允许完整本地化 key 覆盖并回退到商品 ID。 */
  void rebuildProductDisplayNames() {
    GameEconomySnapshot current = snapshot.orElse(null);
    if (current == productNameSnapshot && !productDisplayNames.isEmpty()) {
      return;
    }
    Map<String, String> names = new LinkedHashMap<String, String>();
    if (current != null) {
      for (GameMarketObservation market : current.markets()) {
        for (GameCommodityObservation commodity : market.commodities()) {
          ProductQuoteUiProvider.ProductQuoteKeyV1 key =
              new ProductQuoteUiProvider.ProductQuoteKeyV1(commodity.sourceModId(), commodity.id());
          if (!names.containsKey(key.identity())) {
            String localizedKey =
                "sxb.ui.commodity.name." + key.sourceModId() + "." + key.commodityId();
            names.put(key.identity(), localization.text(localizedKey, commodity.displayName()));
          }
        }
      }
    }
    productNameSnapshot = current;
    productDisplayNames = Collections.unmodifiableMap(names);
  }

  String optionalPriceText(OptionalLong raw) {
    return raw.isPresent() ? priceText(Price.ofRaw(raw.getAsLong())) : "-";
  }

  static String commodityTickText(long gameDay, long tick) {
    return StarsectorCampaignTime.gameDate(gameDay) + "/" + tick;
  }

  List<String> marketIdsForWatchlist(CommittedSnapshotV1 snapshot) {
    // 自选集合必须保持完整；行数和翻页由 retained 视口组件决定，不能在这里截断数据。
    return sortedMarketIdsForActiveFilter(snapshot);
  }

  List<String> sortedMarketIdsForActiveFilter(CommittedSnapshotV1 snapshot) {
    ensureWatchlistInitialized();
    List<String> result = new ArrayList<String>();
    Set<String> activeOrderInstruments = activeOrderInstrumentIds(snapshot);
    switch (assetFilter) {
      case WATCHLIST:
        Set<String> watchHeld = heldInstrumentIds(snapshot);
        for (String instrumentId : snapshot.markets().keySet()) {
          if (watchlistInstrumentIds.contains(instrumentId)
              && (watchHeld.contains(instrumentId)
                  || activeOrderInstruments.contains(instrumentId)
                  || hasCurrentEconomicCoverage(snapshot, instrumentId))
              && (isCatalogBackedInstrument(instrumentId) || watchHeld.contains(instrumentId))) {
            result.add(instrumentId);
          }
        }
        break;
      case STOCKS:
        result.addAll(snapshot.markets().keySet());
        Set<String> stockHoldings = heldInstrumentIds(snapshot);
        result.removeIf(
            instrumentId ->
                (!isCatalogBackedInstrument(instrumentId) && !stockHoldings.contains(instrumentId))
                    || (!stockHoldings.contains(instrumentId)
                        && !activeOrderInstruments.contains(instrumentId)
                        && !hasCurrentEconomicCoverage(snapshot, instrumentId)));
        break;
      case FUTURES:
        break;
      case POSITIONS:
        Set<String> held = heldInstrumentIds(snapshot);
        for (String instrumentId : snapshot.markets().keySet()) {
          if (held.contains(instrumentId)) {
            result.add(instrumentId);
          }
        }
        break;
      default:
        throw new AssertionError("unreachable asset filter");
    }
    if (assetFilter == AssetFilter.STOCKS || assetFilter == AssetFilter.WATCHLIST) {
      collapseCatalogDuplicateInstruments(snapshot, result);
    }
    Collections.sort(result, marketComparator(snapshot));
    return result;
  }

  /**
   * 同一公开目录公司在旧存档里可能残留多个语义行业 lane。
   *
   * <p>行情页只展示一个稳定代表；已有持仓、活动订单和当前选择优先保留，避免隐藏玩家仍需处置的 lane。
   */
  void collapseCatalogDuplicateInstruments(
      CommittedSnapshotV1 snapshot, List<String> instrumentIds) {
    if (companyCatalog.entries().isEmpty() || instrumentIds.size() < 2) {
      return;
    }
    Set<String> held = heldInstrumentIds(snapshot);
    Set<String> ordered = new TreeSet<String>();
    for (org.sectorbourse.contracts.order.OrderReadViewV1 order : snapshot.activeOrders()) {
      ordered.add(order.order().instrumentId());
    }
    Map<String, List<String>> groups = new LinkedHashMap<String, List<String>>();
    for (String instrumentId : instrumentIds) {
      CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
      if (company == null) {
        continue;
      }
      Optional<String> groupKey = companyCatalogEligibility.publicGroupKey(company.identity());
      if (!groupKey.isPresent()) {
        continue;
      }
      groups.computeIfAbsent(groupKey.get(), ignored -> new ArrayList<String>()).add(instrumentId);
    }
    Set<String> retained = new TreeSet<String>();
    for (List<String> group : groups.values()) {
      if (group.size() < 2) {
        continue;
      }
      List<String> required = new ArrayList<String>();
      for (String instrumentId : group) {
        if (instrumentId.equals(selectedInstrumentId)
            || held.contains(instrumentId)
            || ordered.contains(instrumentId)) {
          required.add(instrumentId);
        }
      }
      if (required.isEmpty()) {
        required.add(group.get(0));
      }
      retained.addAll(required);
    }
    instrumentIds.removeIf(
        instrumentId -> {
          CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
          if (company == null) {
            return true;
          }
          Optional<String> groupKey = companyCatalogEligibility.publicGroupKey(company.identity());
          if (!groupKey.isPresent()) {
            return false;
          }
          List<String> group = groups.get(groupKey.get());
          return group != null && group.size() > 1 && !retained.contains(instrumentId);
        });
  }

  static Set<String> heldInstrumentIds(CommittedSnapshotV1 snapshot) {
    TreeSet<String> held = new TreeSet<String>();
    for (CashTradingAccountReadViewV1.LotV1 position : snapshot.positionLots()) {
      if (position.signedQuantityUnits() > 0L) {
        held.add(position.instrumentId());
      }
    }
    return held;
  }

  /** 自选默认空列表；只在玩家明确添加时写入，避免新档自动灌入公司列表。 */
  void ensureWatchlistInitialized() {
    if (watchlistInitialized) {
      return;
    }
    watchlistInitialized = true;
  }

  static Set<String> activeOrderInstrumentIds(CommittedSnapshotV1 snapshot) {
    Set<String> result = new TreeSet<String>();
    for (OrderReadViewV1 order : snapshot.activeOrders()) {
      result.add(order.order().instrumentId());
    }
    return result;
  }

  static boolean hasCurrentEconomicCoverage(CommittedSnapshotV1 snapshot, String instrumentId) {
    FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
    return market != null && market.participantContext().isPresent();
  }

  /** 公开股票列表只接受有正式目录身份的公司；持仓仍由持仓视图保留。 */
  boolean isCatalogBackedInstrument(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company != null
        && companyCatalogEligibility.publicGroupKey(company.identity()).isPresent();
  }

  static Set<String> decodeWatchlistPreference(String raw) {
    Set<String> decoded = new LinkedHashSet<String>();
    if (raw == null || raw.isEmpty()) {
      return decoded;
    }
    for (String instrumentId : raw.split("\\n")) {
      if (!instrumentId.isEmpty()) {
        decoded.add(instrumentId);
      }
    }
    return decoded;
  }

  static String encodeWatchlistPreference(Set<String> instrumentIds) {
    return String.join("\n", new TreeSet<String>(instrumentIds));
  }

  Comparator<String> marketComparator(CommittedSnapshotV1 snapshot) {
    return new Comparator<String>() {

      @Override
      public int compare(String left, String right) {
        if (marketGroupByFaction) {
          int byFaction = factionGroupKey(left).compareToIgnoreCase(factionGroupKey(right));
          if (byFaction != 0) {
            return byFaction;
          }
        }
        int compared;
        switch (marketSort) {
          case MARKET_CAP:
            compared = Long.compare(marketCapProxy(right), marketCapProxy(left));
            break;
          case CHANGE:
          default:
            compared = Double.compare(changeScore(right), changeScore(left));
            break;
        }
        return compared != 0 ? compared : left.compareTo(right);
      }

      long marketCapProxy(String instrumentId) {
        FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
        if (market == null) {
          return 0L;
        }
        OptionalLong marketCap = companyMarketCapMinorUnits(instrumentId, market);
        return marketCap.isPresent() ? marketCap.getAsLong() : 0L;
      }

      String factionGroupKey(String instrumentId) {
        CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
        return company == null ? "" : company.identity().factionId();
      }

      double changeScore(String instrumentId) {
        FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
        if (market == null) {
          return Double.NEGATIVE_INFINITY;
        }
        ViewV1 summary = marketReturnSummary(snapshot, instrumentId, market);
        if (!summary.available() || summary.referencePriceRaw() <= 0L) {
          return Double.NEGATIVE_INFINITY;
        }
        return (summary.displayPriceRaw() - summary.referencePriceRaw())
            / (double) summary.referencePriceRaw();
      }
    };
  }

  String assetFilterText(AssetFilter filter) {
    switch (filter) {
      case WATCHLIST:
        return label("sxb.ui.asset.watchlist", "自选");
      case STOCKS:
        return label("sxb.ui.asset.stocks", "股票");
      case FUTURES:
        return productLabel("sxb.ui.asset.commodities", "Commodities", "商品");
      case POSITIONS:
        return label("sxb.ui.asset.positions", "持仓");
      default:
        throw new AssertionError("unreachable asset filter");
    }
  }

  boolean isAssetFilterVisible(AssetFilter filter) {
    return !stockOnlyProductScope
        || filter == AssetFilter.WATCHLIST
        || filter == AssetFilter.STOCKS
        || filter == AssetFilter.POSITIONS;
  }

  AssetFilter stockOnlyAssetFilter(AssetFilter requested) {
    return isAssetFilterVisible(requested) ? requested : AssetFilter.STOCKS;
  }

  String marketSortText(MarketSort sort) {
    switch (sort) {
      case CHANGE:
        return label("sxb.ui.sort.change", "涨跌");
      case MARKET_CAP:
        return label("sxb.ui.sort.market_cap", "市值");
      default:
        throw new AssertionError("unreachable market sort");
    }
  }

  static String nextFilterValue(String current, List<String> values) {
    if (values.isEmpty()) {
      return null;
    }
    if (current == null) {
      return values.get(0);
    }
    int index = values.indexOf(current);
    if (index < 0 || index + 1 >= values.size()) {
      return null;
    }
    return values.get(index + 1);
  }

  String marketPerformancePeriodText(MarketPerformancePeriodV1 period) {
    switch (period) {
      case WEEK:
        return label("sxb.ui.market.period.week", "周涨跌");
      case MONTH:
        return label("sxb.ui.market.period.month", "月涨跌");
      case QUARTER:
        return label("sxb.ui.market.period.quarter", "3月涨跌");
      case HALF_YEAR:
        return label("sxb.ui.market.period.half_year", "半年涨跌");
      case YEAR:
        return label("sxb.ui.market.period.year", "1年涨跌");
      default:
        throw new AssertionError("unreachable market performance period");
    }
  }

  String assetFilterEmptyText() {
    switch (assetFilter) {
      case WATCHLIST:
        return label("sxb.ui.asset.empty.watchlist", "自选列表为空。");
      case FUTURES:
        return productLabel(
            "sxb.ui.commodity.empty",
            "No committed commodity quotes are available.",
            "当前没有已提交商品报价。");
      case POSITIONS:
        return label("sxb.ui.asset.empty.positions", "当前没有持仓。");
      case STOCKS:
      default:
        return label("sxb.ui.order.no_market", "当前没有已提交市场。");
    }
  }

  /** 账户主区以持仓表为主，底部再显示有界的风险摘要，而不是把全部域拼接成一段文字。 */
  void ensureCompanyResearchSelection() {
    String key = selectedCompanyResearchKey();
    if (key.equals(companyResearchSelectionKey)) {
      return;
    }
    companyResearchSelectionKey = key;
    companyResearchSection = CompanyResearchSectionV1.OVERVIEW;
    companyNewsPage = 0;
  }

  String selectedCompanyResearchKey() {
    Optional<CompanyCatalogEntryV1> catalog = selectedCatalogCompanyEntry();
    if (catalog.isPresent()) {
      return "catalog:" + catalog.get().companyId();
    }
    if (!displaySnapshot().isPresent()) {
      return "";
    }
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(displaySnapshot().get());
    if (!selected.isPresent()) {
      return "";
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company == null
        ? "instrument:" + instrumentId
        : "company:" + company.identity().companyId();
  }

  Optional<CompanyValuationReadViewV1.SignalBalanceV1> companySignalBalanceForDisplay(
      FillStagedCommitMarketStateV1 market) {
    String instrumentId = market.snapshot().instrumentId();
    return companyValuationForDisplay(instrumentId, market)
        .map(CompanyValuationReadViewV1::signalBalance);
  }

  Optional<CompanyValuationReadViewV1> companyValuationForDisplay(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    if (instrumentId == null || instrumentId.isEmpty() || market == null) {
      return Optional.empty();
    }
    Optional<EconomyCompanyProjectionV1> projectionOptional =
        companyFinancialProjectionForInstrument(instrumentId, market.snapshot().dayId());
    if (!projectionOptional.isPresent()) {
      return Optional.empty();
    }
    IndustryDisruptionProjectionV1 disruption =
        companyDisruptionProjectionByInstrument.get(instrumentId);
    Optional<TradingRuntimeSessionV1> runtimeOptional = displayRuntimeSession();
    OptionalLong shares = frozenSharesOutstandingUnits();
    Optional<CampaignStartConfigurationV1> configuration =
        SectorBourseModPlugin.campaignStartConfiguration();
    if (disruption == null
        || !runtimeOptional.isPresent()
        || !shares.isPresent()
        || !configuration.isPresent()) {
      return Optional.empty();
    }
    Price current = market.snapshot().cleanMark();
    CommittedSnapshotV1 snapshot = displaySnapshot().orElse(null);
    TradingRuntimeSessionV1 runtime = runtimeOptional.get();
    if (snapshot == companyValuationSnapshot
        && runtime == companyValuationRuntime
        && instrumentId.equals(companyValuationInstrumentId)
        && current.equals(companyValuationCurrentPrice)) {
      return companyValuationCache;
    }
    try {
      SxbNpcEquityBootstrapPlanValuationPolicyViewV1T valuationPolicy =
          StarsectorCampaignStartSettings.resolveValuationPolicy(configuration.get());
      CompanyValuationQueryV1 query =
          new CompanyValuationQueryV1(
              projectionOptional.get(),
              disruption,
              market.snapshot().dayId(),
              market.participantContext().isPresent()
                  ? market.participantContext().get().sourceSignals()
                  : Collections.<PublicMarketSignalV1>emptyList(),
              shares.getAsLong(),
              valuationPolicy.getMinimumMarketCapCredits(),
              valuationPolicy.getMaximumMarketCapCredits(),
              projectionOptional.get().instrument().instrumentSpec().tickSize(),
              current);
      Optional<CompanyValuationReadViewV1> result = runtime.companyValuation(query);
      companyValuationSnapshot = snapshot;
      companyValuationRuntime = runtime;
      companyValuationInstrumentId = instrumentId;
      companyValuationCurrentPrice = current;
      companyValuationCache = result;
      return result;
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("company valuation unavailable", failure);
      clearCompanyValuationCache();
      return Optional.empty();
    }
  }

  Optional<CompanyValuationGapReadViewV1> companyValuationGapForDisplay(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1> valuation =
        companyValuationForDisplay(instrumentId, market);
    return valuation.isPresent()
        ? valuation.get().valuationGap()
        : Optional.<CompanyValuationGapReadViewV1>empty();
  }

  void clearCompanyValuationCache() {
    companyValuationSnapshot = null;
    companyValuationRuntime = null;
    companyValuationInstrumentId = null;
    companyValuationCurrentPrice = null;
    companyValuationCache = Optional.empty();
  }

  String riskStateText(CommittedSnapshotV1 snapshot) {
    if (!snapshot.riskResult().isPresent()) {
      return riskUnavailableReasonText(Optional.<StockRiskReasonCodeV1>empty());
    }
    if (snapshot.riskResult().get().snapshot().isPresent()) {
      return riskStatusText(snapshot.riskResult().get().snapshot().get().status());
    }
    return riskUnavailableReasonText(snapshot.riskResult().get().reasonCode());
  }

  static PriceChartViewportPresetV1.RangeV1 chartRangeForOption(String presetId) {
    if (OPTION_CHART_RANGE_ALL.equals(presetId)) {
      return PriceChartViewportPresetV1.RangeV1.ALL;
    }
    if (OPTION_CHART_RANGE_1M.equals(presetId)) {
      return PriceChartViewportPresetV1.RangeV1.ONE_MONTH;
    }
    if (OPTION_CHART_RANGE_3M.equals(presetId)) {
      return PriceChartViewportPresetV1.RangeV1.THREE_MONTHS;
    }
    if (OPTION_CHART_RANGE_1Y.equals(presetId)) {
      return PriceChartViewportPresetV1.RangeV1.ONE_YEAR;
    }
    return PriceChartViewportPresetV1.RangeV1.ALL;
  }

  /**
   * 查询不受当前输入草稿影响的最大可买整手数。
   *
   * <p>保证金预览协议的最大数量与请求数量无关，但业务预览会校验当前数量；当前草稿失效时 用最小整手探针仍应能取得真实容量。
   */
  long marginMaximumBuyQuantity(CommittedSnapshotV1 current, FillStagedCommitMarketStateV1 market) {
    if (ticketFinancing != TicketFinancing.MARGIN_LONG
        || ticketSide != TicketSide.BUY
        || ticketMode == TicketMode.STOP) {
      return 0L;
    }
    long lotSize = Math.max(1L, market.snapshot().lotSizeUnits().units());
    if (ticketMarginPreview != null) {
      return boundedMaximumBuyQuantity(ticketMarginPreview.maxBuyQuantity().units(), lotSize);
    }
    MarginLeverageV1 leverage = effectiveTicketMarginLeverage();
    Price conditionalPrice = null;
    if (ticketMode == TicketMode.LIMIT) {
      try {
        conditionalPrice = PLAYER_NUMERIC_INPUT.parsePrice(orderPriceDraft);
      } catch (IllegalArgumentException invalidDraft) {
        conditionalPrice = defaultConditionalPrice(market);
      }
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
            + (conditionalPrice == null ? "-" : conditionalPrice.raw())
            + ":"
            + leverage.halfUnits();
    if (key.equals(ticketMarginMaximumBuyQuantityKey) && ticketMarginMaximumBuyQuantity > 0L) {
      return ticketMarginMaximumBuyQuantity;
    }
    ticketMarginMaximumBuyQuantityKey = key;
    ticketMarginMaximumBuyQuantity = 0L;
    try {
      long probeQuantity =
          ORDER_TICKET_QUANTITY_PROJECTION
              .project(OrderSide.BUY, lotSize, 0L, null, null)
              .minimumQuantityUnits();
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
                probeQuantity,
                "sxb-ui-margin-capacity",
                orderTimeInForce,
                tradingSettings,
                leverage);
      } else {
        command =
            CashOrderTicketFactoryV1.createCustom(
                StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID,
                market.snapshot().instrumentId(),
                current.observation().generationId(),
                market.snapshot().tick(),
                CashOrderTicketFactoryV1.TicketType.LIMIT_BUY,
                probeQuantity,
                conditionalPrice,
                null,
                orderTimeInForce,
                "sxb-ui-margin-capacity",
                leverage);
      }
      Optional<OrderPreviewV1> preview = commandProvider.previewMarginLong(command);
      if (preview.isPresent()
          && preview.get().available()
          && preview.get().marginLong().isPresent()) {
        ticketMarginMaximumBuyQuantity =
            boundedMaximumBuyQuantity(
                preview.get().marginLong().get().maxBuyQuantity().units(), lotSize);
      }
    } catch (RuntimeException failure) {
      ticketMarginMaximumBuyQuantity = 0L;
      logUiSummary("marginCapacity=failed reason=" + failure.getClass().getSimpleName());
    }
    return ticketMarginMaximumBuyQuantity;
  }

  /** “全部”结果必须先夹到可输入上限再向下对齐整手，确保写入草稿后不会被输入解析器重置。 */
  static long boundedMaximumBuyQuantity(long rawMaximumUnits, long lotSize) {
    try {
      Long bounded =
          ORDER_TICKET_QUANTITY_PROJECTION
              .project(
                  OrderSide.BUY, Math.max(1L, lotSize), 0L, Long.valueOf(rawMaximumUnits), null)
              .boundedMaximumBuyQuantityUnits();
      return bounded == null ? 0L : bounded.longValue();
    } catch (RuntimeException | LinkageError failure) {
      return 0L;
    }
  }

  /**
   * 权威读取失败时保留最后一份已提交画面的只读检查器。
   *
   * <p>该方法只读取 display snapshot，不构造命令、不请求 margin preview，也不注册任何按钮； 交易恢复仍必须等待新的 runtime snapshot。
   */
  static List<OrderV2> activeAutoBatchOrders(CommittedSnapshotV1 snapshot, String instrumentId) {
    List<OrderV2> result = new ArrayList<OrderV2>();
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      OrderV2 order = view.order();
      if (order.instrumentId().equals(instrumentId)
          && order.fillPolicy() == OrderFillPolicy.REMAINING_ACTIVE) {
        result.add(order);
      }
    }
    return Collections.unmodifiableList(result);
  }

  String positionClosePercentageText() {
    return label("sxb.ui.position.close_percentage", "平仓比例")
        + " "
        + positionClosePercentageDraft
        + "%";
  }

  String positionCloseQuantityText() {
    long quantity = positionCloseQuantityAt(positionClosePercentageDraft);
    return label("sxb.ui.position.close_quantity", "可平")
        + " "
        + (quantity <= 0L ? "-" : Long.toString(quantity))
        + " "
        + label("sxb.ui.position.shares", "股");
  }

  long positionCloseQuantityAt(int percentage) {
    if (!runtimeSnapshot.isPresent() || selectedInstrumentId == null) {
      return 0L;
    }
    OptionalLong longUnits = sellableQuantity(runtimeSnapshot);
    if (longUnits.isPresent() && longUnits.getAsLong() > 0L) {
      return closeQuantity(longUnits.getAsLong(), percentage, 1L);
    }
    OptionalLong shortQuantity = shortUnits(runtimeSnapshot.get(), selectedInstrumentId);
    return shortQuantity.isPresent()
        ? closeQuantity(shortQuantity.getAsLong(), percentage, Math.max(1L, activeLotSize()))
        : 0L;
  }

  static String marginLeverageText(MarginLeverageV1 leverage) {
    return leverage.toString();
  }

  MarginLeverageV1 effectiveTicketMarginLeverage() {
    return MarginLeverageV1.clampToMaximum(
        ticketMarginLeverage.halfUnits(), tradingSettings.maximumMarginLeverageHalfUnits());
  }

  String signedPercent(long ppm) {
    return String.format(Locale.ROOT, "%+.2f%%", ppm / 10_000d);
  }

  String marketReturnText(ViewV1 summary) {
    switch (summary.status()) {
      case AVAILABLE:
        return signedPercent(summary.changePpm());
      case INSUFFICIENT_HISTORY:
        return label("sxb.ui.market.return.pending", "Pending history");
      case HISTORY_UNAVAILABLE:
        return label("sxb.ui.market.return.failed", "History unavailable");
      default:
        throw new AssertionError("unreachable market return status");
    }
  }

  Optional<RiskAccountProjectionReadViewV1> riskAccountProjection(CommittedSnapshotV1 snapshot) {
    Optional<TradingRuntimeSessionV1> runtimeOptional = displayRuntimeSession();
    TradingRuntimeSessionV1 runtime = runtimeOptional.orElse(null);
    if (riskProjectionCache != null
        && riskProjectionSnapshot == snapshot
        && riskProjectionRuntime == runtime
        && Objects.equals(riskProjectionInstrumentId, selectedInstrumentId)) {
      return Optional.of(riskProjectionCache);
    }
    if (!runtimeOptional.isPresent()) {
      clearRiskAccountProjectionCache();
      return Optional.empty();
    }
    try {
      Optional<RiskAccountProjectionReadViewV1> projected =
          runtimeOptional
              .get()
              .riskAccountProjection(
                  StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID, selectedInstrumentId);
      if (!projected.isPresent()) {
        clearRiskAccountProjectionCache();
        return Optional.empty();
      }
      riskProjectionCache = projected.get();
      riskProjectionSnapshot = snapshot;
      riskProjectionRuntime = runtime;
      riskProjectionInstrumentId = selectedInstrumentId;
      return projected;
    } catch (RuntimeException failure) {
      logUiDetailed(
          "risk account projection failed for "
              + selectedInstrumentId
              + ": "
              + failure.getClass().getSimpleName());
      clearRiskAccountProjectionCache();
      return Optional.empty();
    }
  }

  void clearRiskAccountProjectionCache() {
    riskProjectionCache = null;
    riskProjectionSnapshot = null;
    riskProjectionRuntime = null;
    riskProjectionInstrumentId = null;
  }

  String riskEventLine(RiskEventTimelineViewV1.EventV1 event) {
    StringBuilder line = new StringBuilder();
    line.append(label("sxb.ui.orders.fill_tick", "Market point"))
        .append(' ')
        .append(event.tick())
        .append("   ")
        .append(riskEventKindText(event.kind()))
        .append("   ")
        .append(riskEventSeverityText(event.severity()))
        .append("   ")
        .append(PlayerFacingCopyV1.riskEventSummary(event, this::productLabel));
    if (event.kind() == RiskEventTimelineViewV1.EventKindV1.MARKET) {
      line.append("   ").append(instrumentDisplayName(event.detail()));
    }
    return line.toString();
  }

  String riskEventKindText(RiskEventTimelineViewV1.EventKindV1 kind) {
    switch (kind) {
      case RISK:
        return productLabel("sxb.ui.risk.timeline.kind.risk", "RISK", "风险");
      case MARKET:
        return productLabel("sxb.ui.risk.timeline.kind.market", "MARKET", "市场");
      case ORDER:
        return productLabel("sxb.ui.risk.timeline.kind.order", "ORDER", "订单");
      default:
        return productLabel("sxb.ui.risk.timeline.kind.unknown", "UNKNOWN", "未知");
    }
  }

  String riskEventSeverityText(RiskEventTimelineViewV1.SeverityV1 severity) {
    switch (severity) {
      case INFO:
        return productLabel("sxb.ui.risk.timeline.severity.info", "INFO", "信息");
      case WARNING:
        return productLabel("sxb.ui.risk.timeline.severity.warning", "WARNING", "警告");
      case CRITICAL:
        return productLabel("sxb.ui.risk.timeline.severity.critical", "CRITICAL", "严重");
      default:
        return productLabel("sxb.ui.risk.timeline.severity.unknown", "UNKNOWN", "未知");
    }
  }

  /** 将同一工具的多批持仓压成一行玩家可读摘要。 */
  static Map<String, PositionAggregate> aggregatePositions(
      List<CashTradingAccountReadViewV1.LotV1> positions) {
    Map<String, PositionAggregate> result = new TreeMap<String, PositionAggregate>();
    for (CashTradingAccountReadViewV1.LotV1 position : positions) {
      PositionAggregate aggregate = result.get(position.instrumentId());
      if (aggregate == null) {
        aggregate = new PositionAggregate();
        result.put(position.instrumentId(), aggregate);
      }
      aggregate.add(position);
    }
    return result;
  }

  String dividendStateText(DividendUiPresenterV1.StateV1 state) {
    switch (state) {
      case NO_RUNTIME:
        return productLabel(
            "sxb.ui.dividend.empty.no_runtime", "No dividend runtime is active.", "当前没有运行中的分红系统。");
      case NO_ANNOUNCEMENTS:
        return productLabel(
            "sxb.ui.dividend.empty.no_announcements", "No dividend announcements.", "暂无分红公告。");
      case NO_QUOTES:
        return productLabel(
            "sxb.ui.dividend.empty.no_quotes",
            "No current quotes are available for dividend instruments.",
            "当前没有可用于分红标的的报价。");
      case NO_CLAIMS:
        return productLabel(
            "sxb.ui.dividend.empty.no_claims",
            "No record-day claims for this account.",
            "当前账户没有记录日权益。");
      case NOT_PAY_DAY:
        return productLabel(
            "sxb.ui.dividend.empty.not_pay_day",
            "The dividend payment day has not arrived.",
            "尚未到分红支付日。");
      case NO_PAYABLE_ITEMS:
        return productLabel(
            "sxb.ui.dividend.empty.no_payable_items",
            "No receivable or payable payment item is ready.",
            "当前没有可支付的应收或应付项目。");
      case READY:
        return productLabel("sxb.ui.dividend.status.payable", "Payment is ready.", "可支付。");
      default:
        throw new AssertionError("unreachable dividend state");
    }
  }

  String dividendActionStatusText(DividendUiProvider.DividendActionStatusUiV1 status) {
    switch (status) {
      case ANNOUNCED:
        return productLabel("sxb.ui.dividend.status.announced", "ANNOUNCED", "已公告");
      case RECORDED:
        return productLabel("sxb.ui.dividend.status.recorded", "RECORDED", "已记录");
      case PAYABLE:
        return productLabel("sxb.ui.dividend.status.payable", "PAYABLE", "可支付");
      case PAID:
        return productLabel("sxb.ui.dividend.status.paid", "PAID", "已支付");
      case CANCELLED:
        return productLabel("sxb.ui.dividend.status.cancelled", "CANCELLED", "已取消");
      default:
        throw new AssertionError("unreachable dividend action status");
    }
  }

  String dividendDirectionText(DividendUiProvider.DividendDirectionUiV1 direction) {
    if (direction == DividendUiProvider.DividendDirectionUiV1.RECEIVABLE) {
      return productLabel("sxb.ui.dividend.direction.receivable", "RECEIVABLE", "应收");
    }
    return productLabel("sxb.ui.dividend.direction.payable", "PAYABLE", "应付");
  }

  String dividendReasonText(String reasonCode) {
    if ("PAYMENT_FAILED".equals(reasonCode)) {
      return productLabel(
          "sxb.ui.dividend.reason.payment_failed",
          "The ledger reported a failed payment.",
          "账本返回支付失败。");
    }
    if ("PARTIAL_PAYMENT_REMAINS".equals(reasonCode)) {
      return productLabel(
          "sxb.ui.dividend.reason.partial_remaining",
          "Only part of the claim was paid; the remainder can be retried.",
          "分红仅部分支付，剩余金额可以重试。");
    }
    if ("NO_CURRENT_QUOTE".equals(reasonCode)) {
      return productLabel(
          "sxb.ui.dividend.reason.no_quote",
          "The dividend instrument has no current quote.",
          "当前分红标的没有报价。");
    }
    if ("READY_TO_PAY".equals(reasonCode)) {
      return productLabel("sxb.ui.dividend.status.payable", "Ready to pay.", "可支付。");
    }
    return productLabel(
        "sxb.ui.dividend.empty.no_payable_items",
        "No receivable or payable payment item is ready.",
        "当前没有可支付的应收或应付项目。");
  }

  String diagnosticMarketStatusSummary(CommittedSnapshotV1 snapshot) {
    int active = 0;
    int suspended = 0;
    int delisting = 0;
    int settled = 0;
    int other = 0;
    for (FillStagedCommitMarketStateV1 market : snapshot.markets().values()) {
      switch (market.instrumentStatus()) {
        case ACTIVE:
          active++;
          break;
        case SUSPENDED:
          suspended++;
          break;
        case DELIST_PENDING:
        case TERMINATION_PENDING:
          delisting++;
          break;
        case SETTLED:
          settled++;
          break;
        default:
          other++;
          break;
      }
    }
    return label("sxb.ui.company.lifecycle.active_short", "LISTED")
        + " "
        + active
        + "   "
        + label("sxb.ui.company.lifecycle.suspended_short", "HALT")
        + " "
        + suspended
        + "   "
        + label("sxb.ui.company.lifecycle.delisting_short", "DELIST")
        + " "
        + delisting
        + "   "
        + label("sxb.ui.company.lifecycle.settled_short", "DONE")
        + " "
        + settled
        + "   "
        + label("sxb.ui.diagnostic.other", "OTHER")
        + " "
        + other;
  }

  String workstationTradingLine() {
    PersistenceStatusSummaryV1 persistence = safePersistenceStatus();
    String data = label("sxb.ui.status.data", "DATA") + " " + workstationDataStateText();
    if (!displaySnapshot().isPresent()) {
      return data
          + "   |   "
          + label("sxb.ui.status.save_state", "SAVE")
          + " "
          + persistenceStateText(persistence);
    }
    CommittedSnapshotV1 current = displaySnapshot().get();
    StringBuilder line =
        new StringBuilder(label("sxb.ui.runtime.risk", "RISK"))
            .append(' ')
            .append(riskStateText(current));
    if (current.riskResult().isPresent() && current.riskResult().get().snapshot().isPresent()) {
      line.append("   |   ")
          .append(label("sxb.ui.runtime.margin_ratio", "MARGIN"))
          .append(' ')
          .append(marginRatioText(current.riskResult().get().snapshot().get()));
    }
    line.append("   |   ")
        .append(
            campaignTimePaused()
                ? label("sxb.ui.workstation.paused", "Paused")
                : label("sxb.ui.workstation.running", "Running"));
    return line.append("   |   ").append(data).toString();
  }

  String persistenceStateText(PersistenceStatusSummaryV1 status) {
    return status.writeAllowed()
        ? label("sxb.ui.status.writable", "Writable")
        : label("sxb.ui.status.read_only", "Read-only");
  }

  String workstationDataStateText() {
    if (isRuntimeViewStale()) {
      return label("sxb.ui.status.data_stale", "STALE");
    }
    return displaySnapshot().isPresent()
        ? label("sxb.ui.status.data_committed", "COMMITTED")
        : label("sxb.ui.status.data_unavailable", "UNAVAILABLE");
  }

  String instrumentDisplayName(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company != null) {
      String faction = factionDisplayName(company.identity().factionId());
      String normalizedSector = company.identity().normalizedSector();
      String sector = sectorDisplayName(normalizedSector);
      String fallback =
          sector
              + " "
              + label("sxb.ui.company.entity_suffix", "Industrial Group")
              + " · "
              + faction;
      String displayNameKey = company.identity().displayNameKey();
      String defaultDisplayName =
          displayNameKey.startsWith("sxb.") ? label(displayNameKey, fallback) : fallback;
      String categoryId = CompanyCategoryResolverV1.resolve(normalizedSector);
      String catalogDisplayName =
          companyCatalog.displayName(
              company.identity().factionId(),
              categoryId,
              localization.requestedLocale(),
              defaultDisplayName);
      return companyDisplayNames.resolve(
          company.identity().companyId(), localization.requestedLocale(), catalogDisplayName);
    }
    return label("sxb.ui.workstation.unlisted_company", "Unclassified listed company");
  }

  String instrumentSectorName(String instrumentId) {
    return marketSectorDisplayName(instrumentSectorKey(instrumentId));
  }

  String instrumentSectorKey(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company == null ? "SXB" : company.identity().normalizedSector();
  }

  String marketSectorDisplayName(String sectorId) {
    if (sectorId == null || sectorId.isEmpty() || "SXB".equalsIgnoreCase(sectorId)) {
      return label("sxb.ui.sector.unclassified", "未分类");
    }
    return sectorDisplayName(sectorId);
  }

  /** 详情票据标题只在该页追加行业与代表商品，不改变目录正式显示名。 */
  String instrumentBusinessTitle(String instrumentId) {
    String name = instrumentDisplayName(instrumentId);
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return name;
    }
    String sector = sectorDisplayName(company.identity().normalizedSector());
    String commodities = classifiedCommodityText(company, instrumentId, 2);
    return commodities.isEmpty()
        ? name + " - " + sector
        : name + " - " + sector + " - " + commodities;
  }

  String companyIndustrySupplyText(
      CompanyLifecycleStateV1 company, String instrumentId, int maximumCommodities) {
    String sector = marketSectorDisplayName(company.identity().normalizedSector());
    String supply;
    if (!snapshot.isPresent()) {
      supply =
          label(
              "sxb.ui.company.supply_unavailable", "Current market observations are unavailable.");
    } else {
      String commodities =
          classifiedCommoditySummary(company, instrumentId, maximumCommodities, true);
      supply =
          commodities.isEmpty()
              ? label("sxb.ui.company.supply_none", "No legal supplied goods were identified.")
              : commodities;
    }
    return label("sxb.ui.company.industry", "INDUSTRY")
        + " "
        + sector
        + "   "
        + label("sxb.ui.company.supply_commodities", "PRIMARY SUPPLIED GOODS")
        + " "
        + supply;
  }

  String classifiedCommodityText(
      CompanyLifecycleStateV1 company, String instrumentId, int maximumCommodities) {
    return classifiedCommoditySummary(company, instrumentId, maximumCommodities, false);
  }

  String classifiedCommoditySummary(
      CompanyLifecycleStateV1 company,
      String instrumentId,
      int maximumCommodities,
      boolean includeRemaining) {
    if (!snapshot.isPresent() || maximumCommodities <= 0) {
      return "";
    }
    if (businessTitleSnapshot != snapshot.get()) {
      businessTitleSnapshot = snapshot.get();
      businessTitleCache.clear();
    }
    String cacheKey =
        instrumentId
            + "|"
            + company.stateHash()
            + "|"
            + localization.requestedLocale()
            + "|"
            + maximumCommodities
            + "|"
            + includeRemaining;
    String cached = businessTitleCache.get(cacheKey);
    if (cached != null) {
      return cached;
    }
    String normalizedSector = company.identity().normalizedSector();
    String factionId = company.identity().factionId();
    Set<String> coveredMarkets = new HashSet<String>(company.coveredMarketIds());
    Map<String, GameMarketObservation> marketsById =
        new LinkedHashMap<String, GameMarketObservation>();
    for (GameMarketObservation market : snapshot.get().markets()) {
      marketsById.put(market.marketId(), market);
    }
    Map<String, CommodityDisplayCandidate> byId =
        new LinkedHashMap<String, CommodityDisplayCandidate>();
    for (EconomySectorClassificationV1 result : snapshot.get().classification().results()) {
      if (result.status() != EconomyClassificationStatusV1.CLASSIFIED
          || !result.sectorId().isPresent()
          || !normalizedSector.equals(result.sectorId().get())) {
        continue;
      }
      EconomyIndustryObservationV1 industry = result.observation();
      if (!coveredMarkets.contains(industry.marketId())
          || !factionId.equalsIgnoreCase(industry.normalizedFactionId())) {
        continue;
      }
      GameMarketObservation market = marketsById.get(industry.marketId());
      if (market == null) {
        continue;
      }
      Map<String, GameCommodityObservation> commoditiesById =
          new LinkedHashMap<String, GameCommodityObservation>();
      for (GameCommodityObservation commodity : market.commodities()) {
        commoditiesById.put(commodity.id(), commodity);
      }
      for (GameIndustryObservation sourceIndustry : market.industries()) {
        if (!sourceIndustry.id().equals(industry.industryId())) {
          continue;
        }
        for (String commodityId : sourceIndustry.supplyCommodityIds()) {
          GameCommodityObservation commodity = commoditiesById.get(commodityId);
          if (commodity == null || commodity.illegal() || !commodity.supplyLegal()) {
            continue;
          }
          String label = commodity.displayName() == null ? "" : commodity.displayName().trim();
          if (label.isEmpty()) {
            continue;
          }
          long quantity =
              Math.max((long) commodity.maxSupplyUnits(), (long) commodity.availableUnits());
          CommodityDisplayCandidate existing = byId.get(commodity.id());
          long combined = existing == null ? quantity : saturatedAdd(existing.quantity, quantity);
          byId.put(commodity.id(), new CommodityDisplayCandidate(label, combined));
        }
      }
    }
    List<CommodityDisplayCandidate> ordered =
        new ArrayList<CommodityDisplayCandidate>(byId.values());
    Collections.sort(
        ordered,
        (left, right) -> {
          int byQuantity = Long.compare(right.quantity, left.quantity);
          return byQuantity != 0 ? byQuantity : left.label.compareToIgnoreCase(right.label);
        });
    StringBuilder text = new StringBuilder();
    int shown = Math.min(maximumCommodities, ordered.size());
    for (int index = 0; index < shown; index++) {
      if (text.length() > 0) {
        text.append("、");
      }
      text.append(ordered.get(index).label);
    }
    if (includeRemaining && ordered.size() > shown) {
      if (text.length() > 0) {
        text.append("  ");
      }
      text.append(
          String.format(
              Locale.ROOT, label("sxb.ui.company.supply_more", "%s more"), ordered.size() - shown));
    }
    String result = text.toString();
    businessTitleCache.put(cacheKey, result);
    return result;
  }

  String instrumentSectorCode(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company == null ? "SXB" : sectorCode(company.identity().normalizedSector());
  }

  String factionDisplayName(String factionId) {
    if (snapshot.isPresent()) {
      String factionName = snapshot.get().factionNamesById().get(factionId);
      if (factionName != null) {
        return factionName;
      }
    }
    return factionId;
  }

  /**
   * 为当前已提交快照一次性建立公司展示索引。
   *
   * <p>市场列表和订单表每帧会多次请求显示代码；逐次扫描全部市场会形成二次复杂度，并重复触发公司注册表读取。
   */
  void ensureInstrumentMetadataIndex() {
    CommittedSnapshotV1 current = displaySnapshot().orElse(null);
    TradingRuntimeSessionV1 runtime = displayRuntimeSession().orElse(null);
    if (current == instrumentMetadataSnapshot && runtime == instrumentMetadataRuntime) {
      return;
    }
    if (current == null) {
      instrumentMetadataSnapshot = null;
      instrumentMetadataRuntime = runtime;
      companyByInstrumentId = Collections.emptyMap();
      companyFinancialProjectionClassificationHash = null;
      companyFinancialProjectionDay = Long.MIN_VALUE;
      companyFinancialProjectionCatalogMode = false;
      companyFinancialProjectionByInstrument = Collections.emptyMap();
      clearCompanyValuationCache();
      companyDisruptionProjectionByInstrument = Collections.emptyMap();
      companyNewsArchiveSnapshot = null;
      companyNewsArchiveRuntime = null;
      companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
      return;
    }
    TreeMap<String, CompanyLifecycleStateV1> companies =
        new TreeMap<String, CompanyLifecycleStateV1>();
    for (String instrumentId : current.markets().keySet()) {
      if (runtime == null) {
        break;
      }
      Optional<CompanyLifecycleStateV1> company = runtime.companyForInstrument(instrumentId);
      if (company.isPresent()) {
        companies.put(instrumentId, company.get());
      }
    }
    instrumentMetadataSnapshot = current;
    instrumentMetadataRuntime = runtime;
    companyByInstrumentId = Collections.unmodifiableMap(companies);
  }

  CompanyLifecycleStateV1 companyForInstrumentPresentation(String instrumentId) {
    ensureInstrumentMetadataIndex();
    return companyByInstrumentId.get(instrumentId);
  }

  Optional<EconomyCompanyProjectionV1> companyFinancialProjectionForInstrument(
      String instrumentId, long gameDay) {
    if (instrumentId == null || instrumentId.isEmpty() || gameDay < 0L || !snapshot.isPresent()) {
      return Optional.empty();
    }
    GameEconomySnapshot economy = snapshot.get();
    String classificationHash = economy.classification().classificationHash();
    CompanyLifecycleStateV1 lifecycleState = companyForInstrumentPresentation(instrumentId);
    boolean catalogMode =
        lifecycleState != null
            && CompanyCatalogIdentityModeV1.catalogContinuationEnabled(
                Collections.singletonList(lifecycleState));
    if (!classificationHash.equals(companyFinancialProjectionClassificationHash)
        || companyFinancialProjectionDay != gameDay
        || companyFinancialProjectionCatalogMode != catalogMode) {
      TreeMap<String, EconomyCompanyProjectionV1> projections =
          new TreeMap<String, EconomyCompanyProjectionV1>();
      TreeMap<String, IndustryDisruptionProjectionV1> disruptions =
          new TreeMap<String, IndustryDisruptionProjectionV1>();
      try {
        CompanyCatalogV1 activeCatalog = catalogMode ? companyCatalog : CompanyCatalogV1.empty();
        EconomyCompanyProjectionBatchV1 batch =
            StarsectorEconomyCompanyProjectionAdapterV1.INSTANCE.project(
                economy.classification(),
                StarsectorCompanySettings.loadProjectionPolicy(),
                activeCatalog,
                gameDay);
        for (EconomyCompanyProjectionV1 projection : batch.companies()) {
          String companyInstrumentId = projection.instrument().instrumentSpec().instrumentId();
          projections.put(companyInstrumentId, projection);
        }
        disruptions.putAll(
            StarsectorIndustryDisruptionValuationPortV1.INSTANCE.projectForCompanies(
                batch, economy.classification()));
      } catch (RuntimeException | LinkageError failure) {
        SectorBourseDiagnosticLog.warn(
            LOG, "SXB-UI-COMPANY-FINANCIALS", "company financial projection", failure);
        projections.clear();
        disruptions.clear();
      }
      companyFinancialProjectionClassificationHash = classificationHash;
      companyFinancialProjectionDay = gameDay;
      companyFinancialProjectionCatalogMode = catalogMode;
      companyFinancialProjectionByInstrument = Collections.unmodifiableMap(projections);
      companyDisruptionProjectionByInstrument = Collections.unmodifiableMap(disruptions);
      clearCompanyValuationCache();
    }
    return Optional.ofNullable(companyFinancialProjectionByInstrument.get(instrumentId));
  }

  OptionalLong frozenSharesOutstandingUnits() {
    return SectorBourseModPlugin.campaignBootstrapSharesOutstandingUnits();
  }

  Optional<CompanyFinancialProjectionReadViewV1> companyFinancialForDisplay(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1> valuation =
        companyValuationForDisplay(instrumentId, market);
    return valuation.isPresent()
        ? Optional.of(valuation.get().financial())
        : Optional.<CompanyFinancialProjectionReadViewV1>empty();
  }

  OptionalLong companyMarketCapMinorUnits(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        companyFinancialForDisplay(instrumentId, market);
    return financial.isPresent() ? financial.get().marketCapMinorUnits() : OptionalLong.empty();
  }

  String companyMarketCapText(String instrumentId, FillStagedCommitMarketStateV1 market) {
    OptionalLong marketCap = companyMarketCapMinorUnits(instrumentId, market);
    return marketCap.isPresent()
        ? money(marketCap.getAsLong())
        : label("sxb.ui.company.not_available", "N/A");
  }

  String sharesText(long sharesOutstandingUnits) {
    BigDecimal exact = BigDecimal.valueOf(sharesOutstandingUnits);
    BigDecimal divisor = BigDecimal.ONE;
    String suffix = "";
    if (sharesOutstandingUnits >= 1_000_000_000L) {
      divisor = BigDecimal.valueOf(1_000_000_000L);
      suffix = "B";
    } else if (sharesOutstandingUnits >= 1_000_000L) {
      divisor = BigDecimal.valueOf(1_000_000L);
      suffix = "M";
    } else if (sharesOutstandingUnits >= 1_000L) {
      divisor = BigDecimal.valueOf(1_000L);
      suffix = "K";
    }
    String amount =
        suffix.isEmpty()
            ? Long.toString(sharesOutstandingUnits)
            : exact.divide(divisor, 2, RoundingMode.HALF_UP).toPlainString() + suffix;
    return amount + " " + label("sxb.ui.position.shares", "shares");
  }

  static String humanizeSector(String normalizedSector) {
    String[] words = normalizedSector.split("_");
    StringBuilder result = new StringBuilder();
    for (String word : words) {
      if (word.isEmpty()) {
        continue;
      }
      if (result.length() > 0) {
        result.append(' ');
      }
      result.append(Character.toUpperCase(word.charAt(0)));
      if (word.length() > 1) {
        result.append(word.substring(1));
      }
    }
    return result.toString();
  }

  String sectorDisplayName(String normalizedSector) {
    return label("sxb.ui.sector." + normalizedSector, humanizeSector(normalizedSector));
  }

  String companyCategoryDisplayName(String categoryId) {
    if (CompanyCategoryResolverV1.CIVIL.equals(categoryId)) {
      return productLabel("sxb.ui.company.category.civil", "Civil", "民用");
    }
    if (CompanyCategoryResolverV1.RESOURCES.equals(categoryId)) {
      return productLabel("sxb.ui.company.category.resources", "Resources", "资源");
    }
    if (CompanyCategoryResolverV1.INDUSTRY.equals(categoryId)) {
      return productLabel("sxb.ui.company.category.industry", "Industry", "工业");
    }
    if (CompanyCategoryResolverV1.MEDICAL_RESEARCH.equals(categoryId)) {
      return productLabel(
          "sxb.ui.company.category.medical_research", "Medical & Research", "医疗与研究");
    }
    return productLabel("sxb.ui.company.category.frontier", "Frontier", "边疆");
  }

  String catalogCompanyStatusText(CompanyCatalogEntryV1 entry) {
    String runtimeState = entry.runtimeState().toUpperCase(Locale.ROOT);
    switch (runtimeState) {
      case "PUBLIC":
        return productLabel(
            "sxb.ui.company.catalog_status.public", "CATALOG PUBLIC / NOT LISTED", "目录公开 / 未上市");
      case "ELIGIBLE_UNLISTED":
        return productLabel(
            "sxb.ui.company.catalog_status.eligible", "ELIGIBLE / NOT LISTED", "符合条件 / 未上市");
      case "DORMANT":
        return productLabel(
            "sxb.ui.company.catalog_status.dormant",
            "CANDIDATE / NO ECONOMIC COVERAGE",
            "候选 / 产业未覆盖");
      case "CANDIDATE":
        return productLabel(
            "sxb.ui.company.catalog_status.candidate", "CANDIDATE / NOT LISTED", "候选 / 未上市");
      case "LISTING_REVIEW":
        return productLabel(
            "sxb.ui.company.catalog_status.listing_review", "LISTING REVIEW", "上市审核中");
      case "LISTING_APPROVED":
        return productLabel(
            "sxb.ui.company.catalog_status.listing_approved",
            "APPROVED / PENDING LISTING",
            "已批准 / 待挂牌");
      case "PENDING_LISTING":
        return productLabel(
            "sxb.ui.company.catalog_status.pending_listing", "PENDING LISTING", "待挂牌");
      default:
        return productLabel("sxb.ui.company.catalog_status.unknown", "NOT LISTED", "未上市");
    }
  }

  String catalogCompanyShortStatusText(CompanyCatalogEntryV1 entry) {
    String runtimeState = entry.runtimeState().toUpperCase(Locale.ROOT);
    switch (runtimeState) {
      case "ELIGIBLE_UNLISTED":
        return productLabel("sxb.ui.company.catalog_status.eligible_short", "ELIGIBLE", "待上市");
      case "DORMANT":
      case "CANDIDATE":
        return productLabel("sxb.ui.company.catalog_status.candidate_short", "CANDIDATE", "候选");
      case "LISTING_REVIEW":
        return productLabel("sxb.ui.company.catalog_status.review_short", "REVIEW", "审核中");
      case "LISTING_APPROVED":
        return productLabel("sxb.ui.company.catalog_status.approved_short", "APPROVED", "已批准");
      case "PENDING_LISTING":
        return productLabel("sxb.ui.company.catalog_status.pending_short", "PENDING", "待挂牌");
      case "PUBLIC":
      default:
        return productLabel("sxb.ui.company.catalog_not_listed", "未上市", "未上市");
    }
  }

  static String sectorCode(String normalizedSector) {
    StringBuilder code = new StringBuilder();
    String[] words = normalizedSector.split("_");
    for (String word : words) {
      if (!word.isEmpty() && code.length() < 3) {
        code.append(Character.toUpperCase(word.charAt(0)));
      }
    }
    if (code.length() < 3) {
      String compact = normalizedSector.replaceAll("[^A-Za-z0-9]", "").toUpperCase(Locale.ROOT);
      code.append(compact, 0, Math.min(3 - code.length(), compact.length()));
    }
    while (code.length() < 3) {
      code.append('X');
    }
    return code.substring(0, 3);
  }

  PersistenceStatusSummaryV1 safePersistenceStatus() {
    try {
      PersistenceStatusSummaryV1 status = persistenceStatusProvider.read();
      return status == null
          ? PersistenceStatusSummaryV1.unavailable("SXB-SAVE-STATUS-UNAVAILABLE")
          : status;
    } catch (RuntimeException | LinkageError failure) {
      return PersistenceStatusSummaryV1.unavailable("SXB-SAVE-STATUS-READ-FAILED");
    }
  }

  void ensureChartViewport(String instrumentId, int totalPoints) {
    if (!Objects.equals(chartViewInstrumentId, instrumentId)) {
      chartViewInstrumentId = instrumentId;
      chartViewport = synchronizeChartViewport(null, totalPoints);
      chartViewportPreset = null;
      clearChartHover();
      return;
    }
    chartViewport = synchronizeChartViewport(chartViewport, totalPoints);
    if (chartHoveredCandleIndex >= chartViewport.visiblePointCount()) {
      clearChartHover();
    }
  }

  /** 数据总量未变时直接复用当前视口，避免稳态每帧进入 ABI136 视口更新。 */
  static PriceChartViewportV1 synchronizeChartViewport(
      PriceChartViewportV1 current, int totalPoints) {
    if (current == null) {
      return PriceChartViewportV1.initial(totalPoints);
    }
    if (current.totalPoints() == totalPoints) {
      return current;
    }
    return current.withTotalPoints(totalPoints);
  }

  List<PriceChartProjectedSeriesV1.CandleV1> visibleChartCandles(
      List<PriceChartProjectedSeriesV1.CandleV1> allCandles) {
    return chartWindowMemo.resolve(
        allCandles, chartViewport.startIndex(), chartViewport.endExclusive());
  }

  List<PriceChartAxisModelV1.AxisTickV1> visibleChartAxisTicks(
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles) {
    return chartAxisTickMemo.resolve(visibleCandles);
  }

  List<PriceChartProjectedSeriesV1.CandleV1> projectedChartCandles(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    if (snapshot == chartProjectionSnapshot
        && Objects.equals(instrumentId, chartProjectionInstrumentId)
        && chartPeriod == chartProjectionPeriod) {
      return chartProjectionCache;
    }
    List<CommittedPriceSampleV1> source = committedPriceHistory(snapshot, instrumentId);
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>(source.size());
    List<PriceChartProjectedSeriesV1.ExtremumV1> extremes =
        new ArrayList<PriceChartProjectedSeriesV1.ExtremumV1>();
    for (CommittedPriceSampleV1 sample : source) {
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(
              sample.dayId(),
              sample.tick(),
              sample.price().raw(),
              sample.marketActivityVolumeUnits()));
      if (sample.sessionHighRaw() > 0L && sample.sessionLowRaw() > 0L) {
        extremes.add(
            new PriceChartProjectedSeriesV1.ExtremumV1(
                sample.dayId(), sample.tick(), sample.sessionHighRaw()));
        extremes.add(
            new PriceChartProjectedSeriesV1.ExtremumV1(
                sample.dayId(), sample.tick(), sample.sessionLowRaw()));
      }
    }
    for (CashTradingAccountReadViewV1.FillV1 fill : snapshot.account().recentFills()) {
      if (!instrumentId.equals(fill.instrumentId())) {
        continue;
      }
      extremes.add(
          new PriceChartProjectedSeriesV1.ExtremumV1(
              fill.gameDay(), fill.transactionTick(), fill.fillPrice().raw()));
    }
    chartProjectionSnapshot = snapshot;
    chartProjectionInstrumentId = instrumentId;
    chartProjectionPeriod = chartPeriod;
    chartProjectionCache =
        PriceChartProjectedSeriesV1.projectWithExtremes(
            samples, extremes, chartPeriod, TradingRuntimeSessionV1.MAX_PRICE_HISTORY_PAGE_SAMPLES);
    return chartProjectionCache;
  }

  /** 同一不可变快照和标的只读取一次按需价格历史，供当日区间与周期图表共享。 */
  List<CommittedPriceSampleV1> committedPriceHistory(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    if (snapshot == chartHistorySnapshot
        && Objects.equals(instrumentId, chartHistoryInstrumentId)) {
      return chartHistoryCache;
    }
    Optional<TradingRuntimeSessionV1> displayRuntime = displayRuntimeSession();
    List<CommittedPriceSampleV1> source =
        displayRuntime.isPresent()
            ? displayRuntime
                .get()
                .readPriceHistory(
                    instrumentId, TradingRuntimeSessionV1.MAX_PRICE_HISTORY_PAGE_SAMPLES)
            : Collections.<CommittedPriceSampleV1>emptyList();
    chartHistorySnapshot = snapshot;
    chartHistoryInstrumentId = instrumentId;
    chartHistoryCache = source;
    return source;
  }

  /** 返回当前图表上下文对应的真实蜡烛源；商品上下文不读取股票采样。 */
  List<PriceChartProjectedSeriesV1.CandleV1> currentChartCandles() {
    if (isCommodityWorkspaceActive()) {
      return selectedCommodityKey == null
          ? Collections.<PriceChartProjectedSeriesV1.CandleV1>emptyList()
          : projectedCommodityCandles(selectedCommodityKey);
    }
    if (!displaySnapshot().isPresent() || workstationChartInstrumentId == null) {
      return Collections.emptyList();
    }
    return projectedChartCandles(displaySnapshot().get(), workstationChartInstrumentId);
  }

  /**
   * 把 Rust 已提交的单日 OHLC 投影为图表蜡烛。
   *
   * <p>每个真实日线只映射其已报告的 open/high/low/close 和首尾 tick，不生成随机点或价格插值。
   */
  List<PriceChartProjectedSeriesV1.CandleV1> projectedCommodityCandles(
      ProductQuoteUiProvider.ProductQuoteKeyV1 key) {
    if (!productQuoteView.isPresent()) {
      return Collections.emptyList();
    }
    if (!Objects.equals(productQuoteViewHistoryKey, key)) {
      return Collections.emptyList();
    }
    ProductQuoteUiProvider.ProductQuoteUiViewV1 view = productQuoteView.get();
    if (commodityProjectionCacheMatches(
        view,
        key,
        chartPeriod,
        commodityChartProjectionView,
        commodityChartProjectionKey,
        commodityChartProjectionPeriod)) {
      return commodityChartProjectionCache;
    }
    if (!containsCommodity(view, key)) {
      return Collections.emptyList();
    }
    List<PriceChartProjectedSeriesV1.SampleV1> samples =
        new ArrayList<PriceChartProjectedSeriesV1.SampleV1>();
    for (ProductQuoteUiProvider.ProductDailyBarV1 bar : view.history()) {
      long tick = bar.lastTick();
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(bar.gameDay(), bar.firstTick(), bar.openRaw()));
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(bar.gameDay(), bar.firstTick(), bar.highRaw()));
      samples.add(
          new PriceChartProjectedSeriesV1.SampleV1(bar.gameDay(), bar.firstTick(), bar.lowRaw()));
      samples.add(new PriceChartProjectedSeriesV1.SampleV1(bar.gameDay(), tick, bar.closeRaw()));
    }
    commodityChartProjectionView = view;
    commodityChartProjectionKey = key;
    commodityChartProjectionPeriod = chartPeriod;
    commodityChartProjectionCache =
        PriceChartProjectedSeriesV1.project(
            samples, chartPeriod, ProductQuoteUiProvider.MAX_HISTORY_DAYS);
    return commodityChartProjectionCache;
  }

  /** 只有视图实例、商品键和周期同时一致时才复用商品日线投影。 */
  static boolean commodityProjectionCacheMatches(
      ProductQuoteUiProvider.ProductQuoteUiViewV1 view,
      ProductQuoteUiProvider.ProductQuoteKeyV1 key,
      PriceChartPeriodV1 period,
      ProductQuoteUiProvider.ProductQuoteUiViewV1 cachedView,
      ProductQuoteUiProvider.ProductQuoteKeyV1 cachedKey,
      PriceChartPeriodV1 cachedPeriod) {
    return view == cachedView && Objects.equals(key, cachedKey) && period == cachedPeriod;
  }

  /**
   * 复用同一蜡烛列表、可见窗口和副图选择的 MA/MACD/KDJ 派生序列。
   *
   * <p>刷新、十字光标和窗口重绘仍每帧发生，但纯指标计算只在快照、缩放或指标按钮变化时执行。
   */
  PriceChartRenderSeriesV1 chartRenderSeries(List<PriceChartProjectedSeriesV1.CandleV1> candles) {
    if (chartRenderSource == candles
        && chartRenderStartIndex == chartViewport.startIndex()
        && chartRenderEndIndex == chartViewport.endExclusive()
        && chartRenderIndicator == chartIndicator
        && chartRenderSeries != null) {
      return chartRenderSeries;
    }
    chartRenderSource = candles;
    chartRenderStartIndex = chartViewport.startIndex();
    chartRenderEndIndex = chartViewport.endExclusive();
    chartRenderIndicator = chartIndicator;
    chartRenderSeries =
        PriceChartRenderSeriesV1.buildVisible(
            candles, chartRenderStartIndex, chartRenderEndIndex, chartIndicator);
    return chartRenderSeries;
  }

  /** 价格轴视口只作用于当前可见窗口的渲染范围，避免不同标的共享旧的 Y 缩放。 */
  PriceChartPriceViewportV1.RangeV1 chartPriceRange(PriceChartRenderSeriesV1 series) {
    return chartPriceRangeMemo.resolve(chartPriceViewport, series);
  }

  List<PriceChartEventMarkerProjectionV1.InputV1> chartEventInputs(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    Optional<FillStagedCommitMarketStateV1> market = marketForInstrument(snapshot, instrumentId);
    if (!market.isPresent() || !market.get().participantContext().isPresent()) {
      return Collections.emptyList();
    }
    List<PriceChartEventMarkerProjectionV1.InputV1> inputs =
        new ArrayList<PriceChartEventMarkerProjectionV1.InputV1>();
    for (PublicMarketSignalV1 signal : market.get().participantContext().get().sourceSignals()) {
      inputs.add(
          new PriceChartEventMarkerProjectionV1.InputV1(
              signal.sourceDay(),
              signal.effectivePressureDeltaBps().minorUnits(),
              signal.sourceHash()));
    }
    return inputs;
  }

  List<PriceChartOverlayProjectionV1.InputV1> chartOverlayInputs(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    List<PriceChartOverlayProjectionV1.InputV1> inputs =
        new ArrayList<PriceChartOverlayProjectionV1.InputV1>();
    marketForInstrument(snapshot, instrumentId)
        .ifPresent(
            market ->
                inputs.add(
                    new PriceChartOverlayProjectionV1.InputV1(
                        instrumentId,
                        PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE,
                        market.snapshot().cleanMark().raw(),
                        -1L,
                        -1L,
                        "current-mark")));
    OptionalLong averageCostRaw = averagePositionCostRaw(snapshot, instrumentId);
    if (averageCostRaw.isPresent()) {
      inputs.add(
          new PriceChartOverlayProjectionV1.InputV1(
              instrumentId,
              PriceChartOverlayProjectionV1.Kind.POSITION_COST,
              averageCostRaw.getAsLong(),
              -1L,
              -1L,
              "position-cost"));
    }
    snapshot
        .riskResult()
        .flatMap(result -> result.snapshot())
        .flatMap(risk -> LIQUIDATION_PRICE_ESTIMATOR.estimate(risk, instrumentId))
        .ifPresent(
            price ->
                inputs.add(
                    new PriceChartOverlayProjectionV1.InputV1(
                        instrumentId,
                        PriceChartOverlayProjectionV1.Kind.LIQUIDATION,
                        price.raw(),
                        -1L,
                        -1L,
                        "risk-liquidation-estimate")));
    for (OrderReadViewV1 active : snapshot.activeOrders()) {
      OrderV2 order = active.order();
      if (!instrumentId.equals(order.instrumentId())) {
        continue;
      }
      Optional<Price> line =
          order.orderType() == OrderType.BASIC_STOP ? order.triggerPrice() : order.limitPrice();
      if (!line.isPresent()) {
        continue;
      }
      PriceChartOverlayProjectionV1.Kind kind =
          order.orderType() == OrderType.BASIC_STOP
              ? PriceChartOverlayProjectionV1.Kind.STOP_TRIGGER
              : order.side() == OrderSide.BUY
                  ? PriceChartOverlayProjectionV1.Kind.LIMIT_BUY
                  : PriceChartOverlayProjectionV1.Kind.LIMIT_SELL;
      inputs.add(
          new PriceChartOverlayProjectionV1.InputV1(
              instrumentId, kind, line.get().raw(), -1L, -1L, "order-" + order.orderId()));
    }
    for (CashTradingAccountReadViewV1.FillV1 fill : snapshot.account().recentFills()) {
      if (!instrumentId.equals(fill.instrumentId())) {
        continue;
      }
      inputs.add(
          new PriceChartOverlayProjectionV1.InputV1(
              instrumentId,
              chartFillKind(snapshot, fill),
              fill.fillPrice().raw(),
              fill.gameDay(),
              fill.transactionTick(),
              "fill-" + fill.fillId()));
    }
    return inputs;
  }

  static PriceChartOverlayProjectionV1.Kind chartFillKind(
      CommittedSnapshotV1 snapshot, CashTradingAccountReadViewV1.FillV1 fill) {
    String orderId = fill.orderId();
    for (OrderReadViewV1 order : snapshot.activeOrders()) {
      if (orderId.equals(order.order().orderId())
          && order.order().orderType() == OrderType.BASIC_STOP) {
        return PriceChartOverlayProjectionV1.Kind.RISK_FILL;
      }
    }
    for (OrderReadViewV1 order : snapshot.terminalOrders()) {
      if (orderId.equals(order.order().orderId())
          && order.order().orderType() == OrderType.BASIC_STOP) {
        return PriceChartOverlayProjectionV1.Kind.RISK_FILL;
      }
    }
    return fill.side() == OrderSide.BUY
        ? PriceChartOverlayProjectionV1.Kind.BUY_FILL
        : PriceChartOverlayProjectionV1.Kind.SELL_FILL;
  }

  static int markerCandleIndex(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      PriceChartOverlayProjectionV1.OverlayV1 overlay) {
    for (int index = 0; index < candles.size(); index++) {
      PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
      if (overlay.dayId() < candle.startDayId() || overlay.dayId() > candle.endDayId()) {
        continue;
      }
      if (overlay.dayId() == candle.startDayId() && overlay.tick() < candle.startTick()) {
        continue;
      }
      if (overlay.dayId() == candle.endDayId() && overlay.tick() > candle.endTick()) {
        continue;
      }
      return index;
    }
    return -1;
  }

  static String chartOverlayCode(PriceChartOverlayProjectionV1.Kind kind) {
    switch (kind) {
      case POSITION_COST:
        return "COST";
      case LIQUIDATION:
        return "LIQ";
      case STOP_TRIGGER:
        return "SL";
      case TAKE_PROFIT:
        return "TP";
      case LIMIT_BUY:
        return "BUY";
      case LIMIT_SELL:
        return "SELL";
      default:
        return "";
    }
  }

  static OptionalLong averagePositionCostRaw(CommittedSnapshotV1 snapshot, String instrumentId) {
    long units = 0L;
    BigDecimal totalCost = BigDecimal.ZERO;
    try {
      for (CashTradingAccountReadViewV1.LotV1 position : snapshot.positionLots()) {
        if (!instrumentId.equals(position.instrumentId())) {
          continue;
        }
        units = Math.addExact(units, position.signedQuantityUnits());
        totalCost =
            totalCost.add(
                position
                    .costPerUnit()
                    .toBigDecimal()
                    .multiply(BigDecimal.valueOf(position.signedQuantityUnits())));
      }
      if (units <= 0L) {
        return OptionalLong.empty();
      }
      BigDecimal average =
          totalCost.divide(BigDecimal.valueOf(units), Money.DECIMAL_SCALE, RoundingMode.HALF_UP);
      long raw = average.movePointRight(4).setScale(0, RoundingMode.HALF_UP).longValueExact();
      return raw > 0L && raw <= Price.MAX_RAW ? OptionalLong.of(raw) : OptionalLong.empty();
    } catch (ArithmeticException failure) {
      return OptionalLong.empty();
    }
  }

  void clearChartHover() {
    chartCrosshairVisible = false;
    chartHoveredCandleIndex = -1;
    ui().refreshChartReadoutLabel();
  }

  /** 关闭工作站时释放当前图表派生对象与商品报价查找结果，禁止跨会话保留。 */
  void clearChartHotpathCaches() {
    chartWindowMemo.clear();
    chartPriceRangeMemo.clear();
    chartAxisTickMemo.clear();
    chartReadoutTextMemo.clear();
    productQuoteViewHistoryKey = null;
    commodityChartProjectionKey = null;
    commodityLegendView = null;
    commodityLegendTextCache = null;
    selectedCommodityQuoteView = null;
    selectedCommodityQuoteKey = null;
    selectedCommodityQuoteValue = null;
    selectedCommodityQuoteResolved = false;
  }

  String chartReadoutText() {
    // 玩家抬头只保留均线读数；视口范围与模型活动量属于内部诊断，不再暴露到界面。
    return chartMovingAverageText();
  }

  String chartIndicatorLegendText() {
    if (isCommodityWorkspaceActive()) {
      ProductQuoteUiProvider.ProductQuoteUiViewV1 view = productQuoteView.orElse(null);
      if (view != commodityLegendView || commodityLegendTextCache == null) {
        commodityLegendView = view;
        commodityLegendTextCache =
            productLabel("sxb.ui.commodity.chart.real_daily", "REAL DAILY OHLC", "真实日线 OHLC")
                + "   "
                + productLabel("sxb.ui.commodity.daily_bars", "DAILY BARS", "日线")
                + " "
                + (view == null ? 0 : view.history().size())
                + "   "
                + productLabel("sxb.ui.commodity.no_volume_short", "NO VOLUME", "无成交量");
      }
      return commodityLegendTextCache;
    }
    if ((!displaySnapshot().isPresent() && !isCommodityWorkspaceActive())
        || workstationChartInstrumentId == null) {
      return "";
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles = currentChartCandles();
    if (candles.isEmpty()) {
      return "";
    }
    if (chartIndicator == PriceChartIndicatorV1.NONE) {
      // 指标关闭时不再把内部“模型活动量”诊断读数显示给玩家；成交量由 VOL 抬头表达。
      return "";
    }
    if (workstationChartWidth > 0f && workstationChartWidth < 520f) {
      return chartIndicatorText();
    }
    PriceChartRenderSeriesV1 series = chartRenderSeries(candles);
    if (chartIndicator == PriceChartIndicatorV1.MACD) {
      return "MACD(12,26,9)  DIF "
          + lastIndicatorValue(series.macd().dif(), true)
          + "   DEA "
          + lastIndicatorValue(series.macd().dea(), true)
          + "   HIST "
          + lastIndicatorValue(series.macd().histogram(), true);
    }
    return "KDJ(9,3,3)  K "
        + lastIndicatorValue(series.kdj().k(), false)
        + "   D "
        + lastIndicatorValue(series.kdj().d(), false)
        + "   J "
        + lastIndicatorValue(series.kdj().j(), false);
  }

  static String lastIndicatorValue(List<OptionalLong> values, boolean priceRaw) {
    for (int index = values.size() - 1; index >= 0; index--) {
      if (values.get(index).isPresent()) {
        long value = values.get(index).getAsLong();
        if (priceRaw) {
          return BigDecimal.valueOf(value, 4).stripTrailingZeros().toPlainString();
        }
        return BigDecimal.valueOf(value, 2).stripTrailingZeros().toPlainString();
      }
    }
    return "-";
  }

  String chartPeriodText() {
    switch (chartPeriod) {
      case TICK:
        return label("sxb.ui.chart.period.tick", "TICK K");
      case FIVE_DAY:
        return label("sxb.ui.chart.period.five_day", "5D K");
      case DAY:
        return label("sxb.ui.chart.period.day", "DAY K");
      case WEEK:
        return label("sxb.ui.chart.period.week", "WEEK K");
      case MONTH:
        return label("sxb.ui.chart.period.month", "MONTH K");
      case QUARTER:
        return label("sxb.ui.chart.period.quarter", "3M K");
      case HALF_YEAR:
        return label("sxb.ui.chart.period.half_year", "6M K");
      case YEAR:
        return label("sxb.ui.chart.period.year", "YEAR K");
      default:
        throw new AssertionError("unreachable chart period");
    }
  }

  String chartQuickPeriodText(PriceChartPeriodV1 period) {
    switch (period) {
      case TICK:
        return label("sxb.ui.chart.period.tick", "分时");
      case FIVE_DAY:
        return label("sxb.ui.chart.period.five_day", "5日");
      case DAY:
        return label("sxb.ui.chart.period.day", "日K");
      case WEEK:
        return label("sxb.ui.chart.period.week", "周K");
      case MONTH:
        return label("sxb.ui.chart.period.month", "月K");
      case QUARTER:
        return label("sxb.ui.chart.period.quarter", "3月");
      case HALF_YEAR:
        return label("sxb.ui.chart.period.half_year", "6月");
      case YEAR:
        return label("sxb.ui.chart.period.year", "1年");
      default:
        throw new IllegalArgumentException("period is not part of the quick strip: " + period);
    }
  }

  static PriceChartPeriodV1 nextChartPeriod(PriceChartPeriodV1 current) {
    switch (current) {
      case TICK:
        return PriceChartPeriodV1.DAY;
      case FIVE_DAY:
        return PriceChartPeriodV1.DAY;
      case DAY:
        return PriceChartPeriodV1.WEEK;
      case WEEK:
        return PriceChartPeriodV1.MONTH;
      case MONTH:
        return PriceChartPeriodV1.QUARTER;
      case QUARTER:
        return PriceChartPeriodV1.HALF_YEAR;
      case HALF_YEAR:
        return PriceChartPeriodV1.YEAR;
      case YEAR:
        return PriceChartPeriodV1.DAY;
      default:
        throw new AssertionError("unreachable chart period");
    }
  }

  /** 股票最低周期为日 K；旧分时/五日动作只能收敛到日 K，不能恢复不存在的盘中语义。 */
  PriceChartPeriodV1 normalizeRequestedChartPeriod(PriceChartPeriodV1 requested) {
    if (isCommodityWorkspaceActive()) {
      return isCommodityChartPeriod(requested) ? requested : PriceChartPeriodV1.DAY;
    }
    return requested == PriceChartPeriodV1.TICK || requested == PriceChartPeriodV1.FIVE_DAY
        ? PriceChartPeriodV1.DAY
        : requested;
  }

  String chartIndicatorText() {
    switch (chartIndicator) {
      case NONE:
        return label("sxb.ui.chart.indicator.none", "IND OFF");
      case MACD:
        return "MACD";
      case KDJ:
        return "KDJ";
      default:
        throw new AssertionError("unreachable chart indicator");
    }
  }

  static PriceChartIndicatorV1 nextChartIndicator(PriceChartIndicatorV1 current) {
    switch (current) {
      case NONE:
        return PriceChartIndicatorV1.MACD;
      case MACD:
        return PriceChartIndicatorV1.KDJ;
      case KDJ:
        return PriceChartIndicatorV1.NONE;
      default:
        throw new AssertionError("unreachable chart indicator");
    }
  }

  String chartMovingAverageText() {
    if ((!displaySnapshot().isPresent() && !isCommodityWorkspaceActive())
        || workstationChartInstrumentId == null) {
      return "";
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles = currentChartCandles();
    if (candles.isEmpty()) {
      return "";
    }
    int from = Math.min(chartViewport.startIndex(), candles.size());
    int to = Math.min(chartViewport.endExclusive(), candles.size());
    if (to <= from) {
      return "";
    }
    PriceChartRenderSeriesV1 series = chartRenderSeries(candles);
    if (!chartReadoutTextMemo.matches(series)) {
      chartReadoutTextMemo.store(
          series,
          "   MA5 "
              + lastIndicatorValue(series.movingAverage5(), true)
              + "   MA10 "
              + lastIndicatorValue(series.movingAverage10(), true)
              + "   MA20 "
              + lastIndicatorValue(series.movingAverage20(), true));
    }
    return chartReadoutTextMemo.value();
  }

  static String chartAxisText(PriceChartAxisModelV1.AxisTickV1 tick) {
    return campaignDateText(tick.dayId());
  }

  static String campaignDateText(long dayId) {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      return Long.toString(dayId);
    }
    Calendar calendar = (Calendar) Global.getSector().getClock().getCal().clone();
    long currentDay = StarsectorCampaignTime.gameDay(Global.getSector().getClock());
    long offset = dayId - currentDay;
    int boundedOffset = (int) Math.max(Integer.MIN_VALUE, Math.min(Integer.MAX_VALUE, offset));
    calendar.add(Calendar.DAY_OF_MONTH, boundedOffset);
    return String.format(
        Locale.ROOT,
        "%04d-%02d-%02d",
        calendar.get(Calendar.YEAR),
        calendar.get(Calendar.MONTH) + 1,
        calendar.get(Calendar.DAY_OF_MONTH));
  }

  static long saturatedAdd(long left, long right) {
    return left >= Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
  }

  /** 把运行时异常压成检查器可显示的稳定短码，不把完整消息带进绘制层。 */
  static String runtimeFailureCode(Throwable failure) {
    for (Throwable current = failure; current != null; current = current.getCause()) {
      if (current instanceof LiveRuntimeClientException) {
        return ((LiveRuntimeClientException) current).diagnosticCode();
      }
    }
    return "SXB-UI-RUNTIME-READ";
  }

  /**
   * 读取一次连贯的已提交运行时快照并更新会话缓存。
   *
   * <p>读取结果只决定状态码；文本呈现留在调用方，避免控制器接触游戏 UI 绘制。临时失败不覆盖最后展示快照， 命令侧仍通过本方法返回的非成功状态丢弃写入能力。
   */
  int readRuntimeSnapshot() {
    try {
      Optional<? extends TradingRuntimeSessionV1> runtimeOptional = runtimeProvider.read();
      if (!runtimeOptional.isPresent()) {
        committedRuntimeRevision = null;
        renderedRuntime = Optional.empty();
        lastRuntimeFailureCode = "SXB-UI-RUNTIME-UNAVAILABLE";
        return RUNTIME_READ_UNAVAILABLE;
      }
      TradingRuntimeSessionV1 runtime = runtimeOptional.get();
      renderedRuntime = Optional.of(runtime);
      // 一次读取快照同时提供账户、持仓、活动订单和市场状态；若在此拼接独立读取，标签和命令选项可能来自不同代际或 tick。
      CommittedSnapshotV1 snapshot =
          runtime.readSnapshot(StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID);
      // 本次渲染后续的工具代码、名称和物料文本必须读取刚捕获的同一快照，不能继续使用上一次刷新结果。
      runtimeSnapshot = Optional.of(snapshot);
      displayRuntimeSnapshot = Optional.of(snapshot);
      displayRuntime = Optional.of(runtime);
      lastRuntimeFailureCode = null;
      committedRuntimeRevision =
          runtime instanceof TradingRuntimeRevisionPortV1
              ? ((TradingRuntimeRevisionPortV1) runtime)
                  .committedRevisionKeyFor(
                      snapshot, StarsectorFreshSessionBootstrap.PLAYER_ACCOUNT_ID)
              : null;
      ensureSelectedMarket(snapshot);
      return RUNTIME_READ_AVAILABLE;
    } catch (RuntimeException | LinkageError failure) {
      committedRuntimeRevision = null;
      renderedRuntime = Optional.empty();
      lastRuntimeFailureCode = runtimeFailureCode(failure);
      SectorBourseDiagnosticLog.warnWithReason(
          LOG, "SXB-UI-RUNTIME-READ", "runtime snapshot", failure);
      return RUNTIME_READ_FAILED;
    }
  }

  /** 命令提交前刷新只读快照；不可用或失败时返回空，拒绝基于过期事实写入。 */
  Optional<CommittedSnapshotV1> refreshRuntimeSessionForCommand() {
    return readRuntimeSnapshot() == RUNTIME_READ_AVAILABLE ? runtimeSnapshot : Optional.empty();
  }

  /** 返回可用于只读展示的快照；权威读取失败时允许继续展示最后一次已提交画面。 */
  Optional<CommittedSnapshotV1> displaySnapshot() {
    return RuntimeSnapshotDisplayPolicyV1.display(runtimeSnapshot, displayRuntimeSnapshot);
  }

  /** 返回仅供展示元数据使用的运行时，不用于命令构造。 */
  Optional<TradingRuntimeSessionV1> displayRuntimeSession() {
    return runtimeSnapshot.isPresent() ? renderedRuntime : displayRuntime;
  }

  /** 当前权威快照缺失但存在可展示快照时，界面处于过期只读状态。 */
  boolean isRuntimeViewStale() {
    return RuntimeSnapshotDisplayPolicyV1.isStale(runtimeSnapshot, displayRuntimeSnapshot);
  }

  void ensureSelectedMarket(CommittedSnapshotV1 snapshot) {
    Set<String> held = heldInstrumentIds(snapshot);
    Set<String> activeOrderInstruments = activeOrderInstrumentIds(snapshot);
    if (selectedInstrumentId != null && snapshot.markets().containsKey(selectedInstrumentId)) {
      if (held.contains(selectedInstrumentId)
          || activeOrderInstruments.contains(selectedInstrumentId)
          || (hasCurrentEconomicCoverage(snapshot, selectedInstrumentId)
              && isCatalogBackedInstrument(selectedInstrumentId))) {
        return;
      }
    }
    for (String instrumentId : snapshot.markets().keySet()) {
      if (isCatalogBackedInstrument(instrumentId)
          && hasCurrentEconomicCoverage(snapshot, instrumentId)) {
        selectInstrument(instrumentId);
        return;
      }
    }
    for (String instrumentId : held) {
      if (snapshot.markets().containsKey(instrumentId)) {
        selectInstrument(instrumentId);
        return;
      }
    }
    for (String instrumentId : activeOrderInstruments) {
      if (snapshot.markets().containsKey(instrumentId)) {
        selectInstrument(instrumentId);
        return;
      }
    }
    Optional<FillStagedCommitMarketStateV1> primary = snapshot.primaryMarket();
    if (primary.isPresent()) {
      selectInstrument(primary.get().snapshot().instrumentId());
      return;
    }
    selectInstrument(
        snapshot.markets().isEmpty() ? null : snapshot.markets().keySet().iterator().next());
  }

  /** 标的切换必须清理与该市场绑定的票据草稿，避免把旧价格或空头模式带到新公司。 */
  void selectInstrument(String instrumentId) {
    if (Objects.equals(selectedInstrumentId, instrumentId) && selectedCatalogCompanyId == null) {
      return;
    }
    selectedInstrumentId = instrumentId;
    selectedCatalogCompanyId = null;
    orderPriceDraft = "";
    orderQuantityDraft = Long.toString(tradingSettings.primaryOrderQuantity());
    ticketFinancing = TicketFinancing.CASH;
    ticketCloseMode = false;
    positionClosePercentageDraft = POSITION_CLOSE_MAX_PERCENT;
    chartViewport = PriceChartViewportV1.initial(0);
    chartPriceViewport = PriceChartPriceViewportV1.initial();
    chartViewportPreset = null;
    chartViewInstrumentId = null;
    clearChartHover();
  }

  Optional<FillStagedCommitMarketStateV1> selectedMarket(CommittedSnapshotV1 snapshot) {
    if (selectedInstrumentId != null) {
      FillStagedCommitMarketStateV1 selected = snapshot.markets().get(selectedInstrumentId);
      if (selected != null) {
        return Optional.of(selected);
      }
    }
    return snapshot.primaryMarket();
  }

  boolean showsAccountSummary() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.ORDERS || workspace == WorkspaceId.ACCOUNT;
  }

  boolean showsRisk() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.ACCOUNT;
  }

  boolean showsQuote() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.INSTRUMENT || workspace == WorkspaceId.COMPANY_RESEARCH;
  }

  boolean showsOrders() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.ORDERS;
  }

  boolean terminationSettlementReady(CommittedSnapshotV1 current) {
    if (!renderedRuntime.isPresent()) {
      return false;
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(current);
    if (!market.isPresent()) {
      return false;
    }
    String instrumentId = market.get().snapshot().instrumentId();
    Optional<org.sectorbourse.contracts.company.CompanyLifecycleStateV1> company =
        Optional.ofNullable(companyForInstrumentPresentation(instrumentId));
    if (!company.isPresent()
        || company.get().listed()
        || company.get().instrumentLifecycle()
            != org.sectorbourse.contracts.company.InstrumentLifecycle.DELIST_PENDING) {
      return false;
    }
    return current
        .lifecycleTerminalStatus(instrumentId)
        .map(
            lifecycle ->
                lifecycle.instrumentStatus() == InstrumentStatus.DELIST_PENDING
                    && lifecycle.cashSettlementReady())
        .orElse(false);
  }

  String instrumentStatusText(InstrumentStatus status) {
    return PlayerFacingCopyV1.instrumentStatus(status, this::productLabel);
  }

  String instrumentStatusWithReason(FillStagedCommitMarketStateV1 market) {
    if (market.instrumentStatus() == InstrumentStatus.SUSPENDED
        && !market.participantContext().isPresent()) {
      return label("sxb.ui.status.suspended_no_economy", "SUSPENDED / NO CURRENT ECONOMY COVERAGE");
    }
    return instrumentStatusText(market.instrumentStatus());
  }

  String orderTypeText(OrderType type) {
    return PlayerFacingCopyV1.orderType(type, this::productLabel);
  }

  String orderTimeInForceText(TimeInForce value) {
    return PlayerFacingCopyV1.timeInForce(value, this::productLabel);
  }

  String orderExecutionSuffix(OrderV2 order) {
    return order.fillPolicy() == OrderFillPolicy.REMAINING_ACTIVE
        ? "·" + label("sxb.ui.orders.batch_short", "智能")
        : "";
  }

  String sideText(OrderSide side) {
    return PlayerFacingCopyV1.orderSide(side, this::productLabel);
  }

  String orderCommandStatusText(OrderCommandStatusV1 status) {
    return PlayerFacingCopyV1.orderCommandStatus(status, this::productLabel);
  }

  String riskStatusText(StockRiskStatusV1 status) {
    return PlayerFacingCopyV1.riskStatus(status, this::productLabel);
  }

  String riskUnavailableReasonText(Optional<StockRiskReasonCodeV1> reason) {
    return PlayerFacingCopyV1.riskUnavailableReason(
        reason == null ? null : reason.orElse(null), this::productLabel);
  }

  String availabilityText(InstrumentAvailability availability) {
    return PlayerFacingCopyV1.availability(availability, this::productLabel);
  }

  String walletModeText(WalletShortTransactionModeV1 mode) {
    switch (mode) {
      case DEPOSIT:
        return label("sxb.ui.wallet.mode.deposit", "存入");
      case WITHDRAWAL:
        return label("sxb.ui.wallet.mode.withdraw", "提取");
      case REPAYMENT:
        return label("sxb.ui.wallet.mode.repay", "偿还负债");
      default:
        throw new AssertionError("unreachable wallet mode");
    }
  }

  List<OrderReadViewV1> filteredOrders(CommittedSnapshotV1 snapshot) {
    if (terminalOrderHistory) {
      return snapshot.terminalOrders();
    }
    List<OrderReadViewV1> result = new ArrayList<OrderReadViewV1>();
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      if (orderFilter.matches(view.order().status())) {
        result.add(view);
      }
    }
    return result;
  }

  Optional<OrderReadViewV1> selectedOrder(CommittedSnapshotV1 snapshot) {
    if (selectedOrderId == null) {
      return Optional.empty();
    }
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      if (selectedOrderId.equals(view.order().orderId())) {
        return Optional.of(view);
      }
    }
    for (OrderReadViewV1 view : snapshot.terminalOrders()) {
      if (selectedOrderId.equals(view.order().orderId())) {
        return Optional.of(view);
      }
    }
    return Optional.empty();
  }

  String orderFilterText() {
    switch (orderFilter) {
      case PENDING_TRIGGER:
        return label("sxb.ui.order.status.pending_trigger", "PENDING TRIGGER");
      case ACTIVE:
        return label("sxb.ui.order.status.active", "ACTIVE");
      case PARTIALLY_FILLED:
        return label("sxb.ui.order.status.partial", "PARTIAL");
      case PENDING_PROTECTION:
        return label("sxb.ui.order.status.protection", "PROTECTION");
      case SUSPENDED:
        return label("sxb.ui.order.status.suspended", "SUSPENDED");
      case ALL:
      default:
        return label("sxb.ui.market.filter.all", "ALL");
    }
  }

  String orderReasonText(OrderReasonCode reason) {
    return PlayerFacingCopyV1.orderReason(reason, this::productLabel);
  }

  String orderStatusText(OrderStatus status) {
    return PlayerFacingCopyV1.orderStatus(status, this::productLabel);
  }

  String walletOutcomeText(WalletSagaOutcome outcome) {
    return PlayerFacingCopyV1.walletOutcome(outcome, this::productLabel);
  }

  String settlementStatusText(TerminationSettlementStatusV1 status) {
    return PlayerFacingCopyV1.settlementStatus(status, this::productLabel);
  }

  String settlementReasonText(TerminationSettlementReasonCodeV1 reason) {
    return PlayerFacingCopyV1.settlementReason(reason, this::productLabel);
  }

  String persistenceSaveEventText(PersistenceSaveEventV1 event) {
    return PlayerFacingCopyV1.persistenceSaveEvent(event, this::productLabel);
  }

  String companyStructureText(CompanyAggregationKindV1 kind) {
    return kind == CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY
        ? label("sxb.ui.company.structure.independent", "INDEPENDENT")
        : label("sxb.ui.company.structure.consortium", "SECTOR CONSORTIUM");
  }

  String companyLifecycleText(InstrumentLifecycle lifecycle) {
    switch (lifecycle) {
      case ACTIVE:
        return label("sxb.ui.company.lifecycle.active", "ACTIVE");
      case SUSPENDED:
        return label("sxb.ui.company.lifecycle.suspended", "SUSPENDED");
      case DELIST_PENDING:
        return label("sxb.ui.company.lifecycle.delisting", "DELIST PENDING");
      case SETTLED:
        return label("sxb.ui.company.lifecycle.settled", "SETTLED");
      default:
        throw new AssertionError("unreachable company lifecycle");
    }
  }

  String signedMoney(long minorUnits) {
    if (minorUnits == Long.MIN_VALUE) {
      return "-";
    }
    return (minorUnits > 0L ? "+" : "") + money(minorUnits);
  }

  String optionalMoney(OptionalLong minorUnits) {
    return minorUnits.isPresent() ? money(minorUnits.getAsLong()) : "-";
  }

  String optionalSignedMoney(OptionalLong minorUnits) {
    return minorUnits.isPresent() ? signedMoney(minorUnits.getAsLong()) : "-";
  }

  static Optional<FillStagedCommitMarketStateV1> marketForInstrument(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
    return market == null ? Optional.<FillStagedCommitMarketStateV1>empty() : Optional.of(market);
  }

  String money(long minorUnits) {
    return creditAmountFormatter.compactCredits(minorUnits);
  }

  String marginRatioText(StockRiskSnapshotV1 risk) {
    return risk.marginRatioPpm().isPresent()
        ? BigDecimal.valueOf(risk.marginRatioPpm().getAsLong(), 4)
                .stripTrailingZeros()
                .toPlainString()
            + "%"
        : "-";
  }

  static String percent(RateBps rate) {
    return BigDecimal.valueOf(rate.minorUnits(), 6).stripTrailingZeros().toPlainString();
  }

  static String priceText(Price price) {
    return rawPriceText(price.raw());
  }

  static String rawPriceText(long raw) {
    BigDecimal value = BigDecimal.valueOf(raw, Money.DECIMAL_SCALE).stripTrailingZeros();
    return (value.scale() < 2 ? value.setScale(2) : value).toPlainString();
  }

  static String priceDeltaText(long delta) {
    BigDecimal value = BigDecimal.valueOf(delta, Money.DECIMAL_SCALE).abs().stripTrailingZeros();
    return (value.scale() < 2 ? value.setScale(2) : value).toPlainString();
  }

  static String bidAskSpreadText(FillStagedCommitMarketStateV1 market) {
    try {
      long spread =
          Math.subtractExact(market.snapshot().ask().raw(), market.snapshot().bid().raw());
      return spread < 0L ? "-" : rawPriceText(spread);
    } catch (ArithmeticException overflow) {
      return "-";
    }
  }

  static String priceChangePercent(Price previous, Price current) {
    if (previous.raw() == 0L) {
      return "-";
    }
    BigDecimal change =
        BigDecimal.valueOf(current.raw() - previous.raw())
            .multiply(BigDecimal.valueOf(100L))
            .divide(BigDecimal.valueOf(previous.raw()), 2, RoundingMode.HALF_UP);
    String sign = change.signum() > 0 ? "+" : "";
    return sign + change.stripTrailingZeros().toPlainString() + "%";
  }

  static String optionalVolumeValue(OptionalLong value) {
    return value != null && value.isPresent()
        ? String.format(Locale.ROOT, "%,d", value.getAsLong())
        : "-";
  }

  static String signedReturnPercent(long realizedPnlMinorUnits, long costMinorUnits) {
    if (costMinorUnits <= 0L) {
      return "-";
    }
    BigDecimal change =
        BigDecimal.valueOf(realizedPnlMinorUnits)
            .multiply(BigDecimal.valueOf(100L))
            .divide(BigDecimal.valueOf(costMinorUnits), 2, RoundingMode.HALF_UP);
    String sign = change.signum() > 0 ? "+" : "";
    return sign + change.stripTrailingZeros().toPlainString() + "%";
  }

  CashOrderTicketFactoryV1.TicketType currentTicketType() {
    if (ticketFinancing == TicketFinancing.SHORT_OPEN) {
      return ticketMode == TicketMode.LIMIT
          ? CashOrderTicketFactoryV1.TicketType.OPEN_SHORT_LIMIT
          : CashOrderTicketFactoryV1.TicketType.OPEN_SHORT_MARKET;
    }
    if (ticketFinancing == TicketFinancing.SHORT_CLOSE) {
      return ticketMode == TicketMode.LIMIT
          ? CashOrderTicketFactoryV1.TicketType.CLOSE_SHORT_LIMIT
          : CashOrderTicketFactoryV1.TicketType.CLOSE_SHORT_MARKET;
    }
    if (ticketSide == TicketSide.BUY) {
      return ticketMode == TicketMode.LIMIT
          ? CashOrderTicketFactoryV1.TicketType.LIMIT_BUY
          : CashOrderTicketFactoryV1.TicketType.MARKET_BUY;
    }
    if (ticketMode == TicketMode.LIMIT) {
      return CashOrderTicketFactoryV1.TicketType.LIMIT_SELL;
    }
    if (ticketMode == TicketMode.STOP) {
      return CashOrderTicketFactoryV1.TicketType.STOP_SELL;
    }
    return CashOrderTicketFactoryV1.TicketType.MARKET_SELL;
  }

  String ticketSubmitText(boolean hasActiveBatch) {
    if (hasActiveBatch) {
      return label("sxb.ui.ticket.auto_batch_exists", "已有智能委托");
    }
    String action;
    if (ticketCloseMode) {
      action = label("sxb.ui.position.close_submit", "CLOSE POSITION");
    } else if (ticketFinancing == TicketFinancing.SHORT_OPEN) {
      action = label("sxb.ui.ticket.open_short", "OPEN SHORT");
    } else if (ticketFinancing == TicketFinancing.SHORT_CLOSE) {
      action = label("sxb.ui.ticket.cover_short", "COVER SHORT");
    } else {
      action =
          ticketSide == TicketSide.BUY
              ? label("sxb.ui.ticket.buy", "BUY").toUpperCase(Locale.ROOT)
              : label("sxb.ui.ticket.sell", "SELL").toUpperCase(Locale.ROOT);
    }
    return ticketAutoBatch && ticketMode != TicketMode.STOP
        ? label("sxb.ui.ticket.batch_prefix", "智能") + " " + action
        : action;
  }

  /** 返回当前市场的 board lot；没有市场快照时使用一股兼容值。 */
  long activeLotSize() {
    if (!runtimeSnapshot.isPresent()) {
      return 1L;
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(runtimeSnapshot.get());
    return market.isPresent() ? market.get().snapshot().lotSizeUnits().units() : 1L;
  }

  OrderSide ticketOrderSide() {
    return ticketSide == TicketSide.BUY ? OrderSide.BUY : OrderSide.SELL;
  }

  /** 在创建预览或提交命令前校验方向相关的数量规则。 */
  boolean validateTicketQuantity(long quantity) {
    if (quantitySatisfiesTicketGrid(quantity)) {
      return true;
    }
    setFeedback(quantityInputErrorMessage(), true);
    ui().render();
    return false;
  }

  boolean quantitySatisfiesTicketGrid(long quantity) {
    return ORDER_TICKET_QUANTITY_PROJECTION
        .project(ticketOrderSide(), Math.max(1L, activeLotSize()), quantity, null, null)
        .requestedQuantityValid();
  }

  String quantityInputErrorMessage() {
    if (ticketSide == TicketSide.SELL) {
      return label(
          "sxb.ui.input.whole_quantity", "Quantity must be a positive whole number of shares.");
    }
    return String.format(
        Locale.ROOT,
        label("sxb.ui.input.lot_quantity", "Quantity must be a positive multiple of %d shares."),
        Math.max(1L, activeLotSize()));
  }

  /** 把快捷按钮数量向上调整为至少一手。 */
  long normalizeQuickQuantity(long configuredQuantity) {
    long lotSize = Math.max(1L, activeLotSize());
    return ORDER_TICKET_QUANTITY_PROJECTION
        .project(ticketOrderSide(), lotSize, configuredQuantity, null, null)
        .normalizedQuantityUnits();
  }

  String defaultExitPlanPriceText() {
    if (exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT) {
      return exitPlanPriceFromPercent(PLAYER_NUMERIC_INPUT.parsePercentBps(exitPlanPercentDraft));
    }
    return exitPlanPriceFromDistance(
        exitPlanMode == ExitPlanMode.STOP_LOSS
            ? (int)
                Math.min(
                    9_999L, Math.max(1L, tradingSettings.stopTriggerDiscountBps().minorUnits()))
            : 500);
  }

  String exitPlanPriceFromPercent(int bps) {
    OptionalLong entryRaw = selectedAverageEntryRaw();
    if (!entryRaw.isPresent()) {
      return "";
    }
    java.math.BigDecimal leverage = selectedEffectiveLeverage();
    java.math.BigDecimal priceMoveBps =
        java.math.BigDecimal.valueOf(bps).divide(leverage, 8, RoundingMode.HALF_UP);
    long basis = 10_000L;
    java.math.BigDecimal factor;
    if (exitPlanMode == ExitPlanMode.STOP_LOSS) {
      if (priceMoveBps.compareTo(java.math.BigDecimal.valueOf(basis)) >= 0) {
        return "";
      }
      factor = java.math.BigDecimal.valueOf(basis).subtract(priceMoveBps);
    } else {
      factor = java.math.BigDecimal.valueOf(basis).add(priceMoveBps);
    }
    long raw =
        java.math.BigDecimal.valueOf(entryRaw.getAsLong())
            .multiply(factor)
            .divide(java.math.BigDecimal.valueOf(basis), 0, RoundingMode.HALF_UP)
            .max(java.math.BigDecimal.ONE)
            .min(java.math.BigDecimal.valueOf(Price.MAX_RAW))
            .longValueExact();
    return priceText(Price.ofRaw(raw));
  }

  /** 返回保证金持仓的有效杠杆；现金仓位按 1x 处理。 */
  java.math.BigDecimal selectedEffectiveLeverage() {
    if (!runtimeSnapshot.isPresent() || selectedInstrumentId == null) {
      return java.math.BigDecimal.ONE;
    }
    Optional<StockRiskSnapshotV1> riskSnapshot =
        runtimeSnapshot.get().riskResult().flatMap(result -> result.snapshot());
    if (!riskSnapshot.isPresent()) {
      return java.math.BigDecimal.ONE;
    }
    for (StockRiskPositionValuationV1 position : riskSnapshot.get().positions()) {
      if (!selectedInstrumentId.equals(position.instrumentId())
          || position.initialMargin().minorUnits() <= 0L) {
        continue;
      }
      java.math.BigDecimal leverage =
          java.math.BigDecimal.valueOf(position.riskNotional().minorUnits())
              .divide(
                  java.math.BigDecimal.valueOf(position.initialMargin().minorUnits()),
                  8,
                  RoundingMode.HALF_UP);
      return leverage.max(java.math.BigDecimal.ONE);
    }
    return java.math.BigDecimal.ONE;
  }

  OptionalLong selectedAverageEntryRaw() {
    if (!runtimeSnapshot.isPresent() || selectedInstrumentId == null) {
      return OptionalLong.empty();
    }
    PositionAggregate position =
        aggregatePositions(runtimeSnapshot.get().positionLots()).get(selectedInstrumentId);
    if (position == null
        || position.units <= 0L
        || position.overflow
        || position.costMinor == Long.MIN_VALUE) {
      return OptionalLong.empty();
    }
    long absoluteCost =
        position.costMinor == Long.MIN_VALUE ? Long.MAX_VALUE : Math.abs(position.costMinor);
    long raw = absoluteCost / position.units;
    return raw > 0L ? OptionalLong.of(raw) : OptionalLong.empty();
  }

  Optional<Price> selectedEstimatedLiquidationPrice() {
    if (!runtimeSnapshot.isPresent() || selectedInstrumentId == null) {
      return Optional.empty();
    }
    return runtimeSnapshot
        .get()
        .riskResult()
        .flatMap(result -> result.snapshot())
        .flatMap(
            riskSnapshot ->
                LIQUIDATION_PRICE_ESTIMATOR.estimate(riskSnapshot, selectedInstrumentId));
  }

  String exitPlanPriceFromDistance(int distanceBps) {
    OptionalLong markRaw = selectedCleanMarkRaw();
    if (!markRaw.isPresent()) {
      return "";
    }
    long basis = 10_000L;
    long factor =
        exitPlanMode == ExitPlanMode.STOP_LOSS
            ? Math.max(1L, basis - Math.min(9_999L, distanceBps))
            : basis + Math.max(1L, distanceBps);
    long raw =
        java.math.BigDecimal.valueOf(markRaw.getAsLong())
            .multiply(java.math.BigDecimal.valueOf(factor))
            .divide(java.math.BigDecimal.valueOf(basis), 0, RoundingMode.HALF_UP)
            .longValueExact();
    return priceText(Price.ofRaw(Math.max(1L, Math.min(Price.MAX_RAW, raw))));
  }

  OptionalLong selectedCleanMarkRaw() {
    if (!runtimeSnapshot.isPresent()) {
      return OptionalLong.empty();
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(runtimeSnapshot.get());
    return market.isPresent()
        ? OptionalLong.of(market.get().snapshot().cleanMark().raw())
        : OptionalLong.empty();
  }

  static long closeQuantity(long totalUnits, int percentage, long step) {
    if (totalUnits <= 0L || percentage <= 0 || percentage > 100 || step <= 0L) {
      return 0L;
    }
    long requested =
        java.math.BigInteger.valueOf(totalUnits)
            .multiply(java.math.BigInteger.valueOf(percentage))
            .divide(java.math.BigInteger.valueOf(100L))
            .longValue();
    if (percentage == 100) {
      requested = totalUnits;
    }
    return requested / step * step;
  }

  /** 使用后端同一预占公式反推包含费用、冲击和价格缓冲后的最大可买整手数量。 */
  long maximumAffordableCashBuyQuantity(
      CommittedSnapshotV1 current, FillStagedCommitMarketStateV1 market) {
    if (ticketSide != TicketSide.BUY || ticketFinancing != TicketFinancing.CASH) {
      return 0L;
    }
    Price reservationBasePrice;
    try {
      Price ask = market.snapshot().ask();
      if (ticketMode == TicketMode.MARKET) {
        reservationBasePrice = ask;
      } else {
        Price limit = PLAYER_NUMERIC_INPUT.parsePrice(orderPriceDraft);
        reservationBasePrice = limit.compareTo(ask) > 0 ? limit : ask;
      }
    } catch (IllegalArgumentException failure) {
      return 0L;
    }
    long lotSize = Math.max(1L, activeLotSize());
    long spendableCash = ticketSpendableCashMinorUnits(current);
    try {
      if (cashReservationPolicy == null) {
        cashReservationPolicy = StarsectorOrderSettings.load();
      }
      OrderTicketQuantityProjectionV1.CashReservationInputV1 financing =
          new OrderTicketQuantityProjectionV1.CashReservationInputV1(
              reservationBasePrice,
              market.snapshot().baseVolumeAtOpen().units(),
              market.impactState().inventoryPressureBps(),
              cashReservationPolicy,
              market.snapshot().temporaryImpactCapBps(),
              Long.valueOf(spendableCash));
      Long maximum =
          ORDER_TICKET_QUANTITY_PROJECTION
              .project(OrderSide.BUY, lotSize, 0L, null, financing)
              .maximumAffordableCashBuyQuantityUnits();
      return maximum == null ? 0L : maximum.longValue();
    } catch (RuntimeException | LinkageError failure) {
      return 0L;
    }
  }

  Price defaultConditionalPrice(FillStagedCommitMarketStateV1 market) {
    if (ticketMode == TicketMode.LIMIT && ticketSide == TicketSide.SELL) {
      return market.snapshot().ask();
    }
    return market.snapshot().bid();
  }

  String estimatedTicketValue(FillStagedCommitMarketStateV1 market) {
    try {
      long quantity = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
      Price price;
      if (ticketMode == TicketMode.MARKET) {
        price = ticketSide == TicketSide.BUY ? market.snapshot().ask() : market.snapshot().bid();
      } else {
        price = PLAYER_NUMERIC_INPUT.parsePrice(orderPriceDraft);
      }
      return money(Math.multiplyExact(price.raw(), quantity));
    } catch (ArithmeticException | IllegalArgumentException failure) {
      return "-";
    }
  }

  /** 保证金票据使用风险快照中的可用保证金，现金余额不能再当作购买力展示。 */
  String ticketAvailableMarginText(CommittedSnapshotV1 current) {
    return current
        .riskResult()
        .flatMap(result -> result.snapshot())
        .map(risk -> money(risk.availableMargin().minorUnits()))
        .orElse("-");
  }

  /** 现金提单最多只能动用未被保证金质押的部分，避免同一笔现金重复使用。 */
  long ticketSpendableCashMinorUnits(CommittedSnapshotV1 current) {
    long cashFree = current.account().cashFree().minorUnits();
    if (!current.riskResult().isPresent() || !current.riskResult().get().snapshot().isPresent()) {
      return 0L;
    }
    long available = current.riskResult().get().snapshot().get().availableMargin().minorUnits();
    return available <= 0L ? 0L : Math.min(Math.max(0L, cashFree), available);
  }

  String ticketSpendableCashText(CommittedSnapshotV1 current) {
    return money(ticketSpendableCashMinorUnits(current));
  }

  Optional<OrderTicketQuantityProjectionV1.EstimateV1> cashReservationEstimate(
      FillStagedCommitMarketStateV1 market, long quantity) {
    if (quantity <= 0L || ticketSide != TicketSide.BUY || ticketFinancing != TicketFinancing.CASH) {
      return Optional.empty();
    }
    try {
      Price basePrice = market.snapshot().ask();
      if (ticketMode == TicketMode.LIMIT) {
        Price limit = PLAYER_NUMERIC_INPUT.parsePrice(orderPriceDraft);
        if (limit.compareTo(basePrice) > 0) {
          basePrice = limit;
        }
      }
      if (cashReservationPolicy == null) {
        cashReservationPolicy = StarsectorOrderSettings.load();
      }
      OrderTicketQuantityProjectionV1.CashReservationInputV1 financing =
          new OrderTicketQuantityProjectionV1.CashReservationInputV1(
              basePrice,
              market.snapshot().baseVolumeAtOpen().units(),
              market.impactState().inventoryPressureBps(),
              cashReservationPolicy,
              market.snapshot().temporaryImpactCapBps(),
              null);
      return Optional.ofNullable(
          ORDER_TICKET_QUANTITY_PROJECTION
              .project(OrderSide.BUY, Math.max(1L, activeLotSize()), quantity, null, financing)
              .cashReservation());
    } catch (RuntimeException | LinkageError failure) {
      return Optional.empty();
    }
  }

  String ticketPositionLine(CommittedSnapshotV1 snapshot, String instrumentId) {
    long units = 0L;
    long shortPositionUnits = shortUnits(snapshot, instrumentId).orElse(0L);
    BigDecimal totalCost = BigDecimal.ZERO;
    try {
      for (CashTradingAccountReadViewV1.LotV1 position : snapshot.positionLots()) {
        if (!instrumentId.equals(position.instrumentId())) {
          continue;
        }
        units = Math.addExact(units, position.signedQuantityUnits());
        totalCost =
            totalCost.add(
                position
                    .costPerUnit()
                    .toBigDecimal()
                    .multiply(BigDecimal.valueOf(position.signedQuantityUnits())));
      }
      if (units <= 0L && shortPositionUnits <= 0L) {
        return label("sxb.ui.company.position_units", "POSITION") + " 0";
      }
      if (units <= 0L) {
        return label("sxb.ui.runtime.short_positions", "SHORT") + " " + shortPositionUnits;
      }
      String shortLine =
          shortPositionUnits > 0L
              ? "   " + label("sxb.ui.runtime.short_positions", "SHORT") + " " + shortPositionUnits
              : "";
      BigDecimal average =
          totalCost.divide(BigDecimal.valueOf(units), Money.DECIMAL_SCALE, RoundingMode.HALF_UP);
      return label("sxb.ui.company.position_units", "POSITION")
          + " "
          + units
          + "   "
          + label("sxb.ui.workstation.average_cost", "AVG")
          + " "
          + average.stripTrailingZeros().toPlainString()
          + shortLine;
    } catch (ArithmeticException failure) {
      return label("sxb.ui.company.position_units", "POSITION") + " -";
    }
  }

  /** 同一标的存在智能委托时禁止再次提交，避免重复点击叠加完整资金预占。 */
  boolean rejectDuplicateAutoBatch(boolean autoBatch, String instrumentId) {
    if (!autoBatch || !runtimeSnapshot.isPresent()) {
      return false;
    }
    int existing = activeAutoBatchOrders(runtimeSnapshot.get(), instrumentId).size();
    if (existing <= 0) {
      return false;
    }
    setFeedback(
        String.format(
            Locale.ROOT,
            label("sxb.ui.ticket.auto_batch_duplicate", "该股票已有 %d 笔智能委托；请先撤销，不能连续点击重复冻结资金。"),
            existing),
        true);
    ui().render();
    return true;
  }

  Optional<CommittedOrderContext> committedOrderContext() {
    if (!synchronizeRuntimeClockForCommand()) {
      setClockAlignmentFeedback();
      return Optional.empty();
    }
    Optional<CommittedSnapshotV1> current = runtimeSnapshot;
    if (!current.isPresent()) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      ui().render();
      return Optional.empty();
    }
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(current.get());
    if (!selected.isPresent()) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      ui().render();
      return Optional.empty();
    }
    CommittedSnapshotV1 runtimeState = current.get();
    FillStagedCommitMarketStateV1 market = selected.get();
    return Optional.of(
        new CommittedOrderContext(
            runtimeState.observation().generationId(),
            market.snapshot().instrumentId(),
            market.snapshot().tick(),
            market.snapshot().bid(),
            market.snapshot().ask()));
  }

  /**
   * 玩家提交订单前把市场推进到当前战役日。
   *
   * <p>日频市场不再由盘中开闭市状态阻塞交易；只读时钟仍必须和游戏日历对齐，避免使用前一日的 tick 和报价构造命令。
   */
  boolean synchronizeRuntimeClockForCommand() {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      runtimeSnapshot = refreshRuntimeSessionForCommand();
      return false;
    }
    boolean aligned =
        runtimeProvider.alignMarketClockForCommand(
            StarsectorCampaignTime.normalizeTimestamp(
                Global.getSector().getClock().getTimestamp()));
    runtimeSnapshot = refreshRuntimeSessionForCommand();
    return aligned;
  }

  void setClockAlignmentFeedback() {
    setFeedback(
        label(
            "sxb.ui.order.clock_not_aligned",
            "The market time is still catching up. Please try again in a moment."),
        true);
    ui().render();
  }

  OptionalLong sellableQuantity(Optional<CommittedSnapshotV1> current) {
    if (!current.isPresent() || !selectedMarket(current.get()).isPresent()) {
      return OptionalLong.empty();
    }
    try {
      return CASH_SELLABLE_QUANTITY_PROJECTION.sellableLongUnits(
          current.get().positionLots(),
          selectedMarket(current.get()).get().snapshot().instrumentId());
    } catch (ArithmeticException | IllegalArgumentException exception) {
      return OptionalLong.empty();
    }
  }

  /** 从同一已提交风险视图汇总当前标的的空头单位，供回补 MAX 使用。 */
  OptionalLong shortUnits(CommittedSnapshotV1 snapshot, String instrumentId) {
    if (instrumentId == null || instrumentId.isEmpty()) {
      return OptionalLong.empty();
    }
    Optional<RiskAccountProjectionReadViewV1> projection = riskAccountProjection(snapshot);
    if (!projection.isPresent()) {
      return OptionalLong.empty();
    }
    try {
      long total = 0L;
      for (StockRiskPositionValuationV1 position : projection.get().riskPositions()) {
        if (!position.instrumentId().equals(instrumentId) || position.signedUnits() >= 0L) {
          continue;
        }
        total = Math.addExact(total, Math.negateExact(position.signedUnits()));
      }
      return total > 0L ? OptionalLong.of(total) : OptionalLong.empty();
    } catch (RuntimeException failure) {
      return OptionalLong.empty();
    }
  }

  String terminationResultText(TerminationSettlementResultV1 result) {
    StringBuilder text =
        new StringBuilder(label("sxb.ui.company.settlement_result", "Termination settlement"))
            .append(": ")
            .append(settlementStatusText(result.status()));
    if (result.cashflow().isPresent()) {
      text.append(" | ")
          .append(label("sxb.ui.company.net_cashflow", "Net cashflow"))
          .append(": ")
          .append(money(result.cashflow().get().netCashflow().minorUnits()))
          .append(" | ")
          .append(label("sxb.ui.company.debt_increase", "Debt"))
          .append(": ")
          .append(money(result.cashflow().get().debtIncrease().minorUnits()));
    }
    result
        .reasonCode()
        .ifPresent(reason -> text.append(" | ").append(settlementReasonText(reason)));
    return text.toString();
  }

  static boolean terminationNeedsAttention(TerminationSettlementResultV1 result) {
    return result.status() != TerminationSettlementStatusV1.APPLIED
        && result.status() != TerminationSettlementStatusV1.REPLAYED;
  }

  WalletRecoverySnapshotV1 walletRecoverySnapshot() {
    try {
      return commandProvider.walletRecoverySnapshot();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][WALLET] Recovery status projection failed.", failure);
      return WalletRecoverySnapshotV1.unavailable("wallet-recovery-projection-failed");
    }
  }

  String walletRecoveryBlockedText() {
    return label(
        "sxb.ui.wallet.operations_blocked",
        "Wallet operations are safety-locked. Save and fully reload the campaign before retrying.");
  }

  String resultText(OrderResultV1 result) {
    StringBuilder text =
        new StringBuilder(label("sxb.ui.order.result", "Order result"))
            .append(": ")
            .append(orderCommandStatusText(result.status()));
    result.reasonCode().ifPresent(reason -> text.append(" | ").append(orderReasonText(reason)));
    result
        .orderView()
        .ifPresent(
            view -> {
              OrderV2 order = view.order();
              long filled =
                  Math.max(
                      0L, order.requestedQuantity().units() - order.remainingQuantity().units());
              text.append(" | ")
                  .append(label("sxb.ui.order.filled_quantity", "已成交"))
                  .append(" ")
                  .append(filled)
                  .append("/")
                  .append(order.requestedQuantity().units());
              if (order.fillPolicy() == OrderFillPolicy.REMAINING_ACTIVE
                  && order.remainingQuantity().units() > 0L) {
                text.append(" | ")
                    .append(label("sxb.ui.order.batch_remaining", "智能剩余"))
                    .append(" ")
                    .append(order.remainingQuantity().units());
              }
            });
    return text.toString();
  }

  String walletResultText(WalletShortTransactionResultV1 result) {
    StringBuilder text =
        new StringBuilder(label("sxb.ui.wallet.result", "Wallet result"))
            .append(": ")
            .append(walletOutcomeText(result.outcome()));
    if (result.ledgerAppliedAmount().minorUnits() > 0L) {
      text.append(" | ")
          .append(label("sxb.ui.wallet.amount", "Applied"))
          .append(": ")
          .append(money(result.ledgerAppliedAmount().minorUnits()));
    }
    if (walletNeedsAttention(result)) {
      text.append(" | ")
          .append(
              label(
                  "sxb.ui.wallet.feedback_hint",
                  "If the status does not update, save and fully reload the campaign."));
    }
    return text.toString();
  }

  static boolean isError(OrderResultV1 result) {
    return result.status() == OrderCommandStatusV1.REJECTED
        || result.status() == OrderCommandStatusV1.RECOVERY_REQUIRED;
  }

  static boolean walletNeedsAttention(WalletShortTransactionResultV1 result) {
    return result.outcome() != WalletSagaOutcome.COMPLETED;
  }

  void setFeedback(String message, boolean error) {
    feedback = message;
    feedbackError = error;
  }

  String nextCommandSuffix(String action) {
    commandSequence++;
    // nanoTime 区分重开的对话框和进程内回调，commandSequence 区分同一时钟值内的命令；这些 ID 只标识尝试，经济幂等仍由内核命令字段和日志保证。
    return action
        + "-"
        + Long.toUnsignedString(System.nanoTime())
        + "-"
        + Long.toUnsignedString(commandSequence);
  }

  static String shortId(String value) {
    // 此值仅用于展示，绝不能作为命令身份。
    return value.substring(0, Math.min(10, value.length()));
  }

  String label(String key, String fallback) {
    return localization.text(key, fallback);
  }

  String workspaceLabel(WorkspaceId workspace) {
    WorkspaceId canonical = WorkspaceId.canonicalForNavigation(workspace);
    switch (canonical) {
      case MARKETS:
        return label(canonical.labelKey(), "Markets");
      case INSTRUMENT:
        return label(canonical.labelKey(), "Trade");
      case ORDERS:
        return label(canonical.labelKey(), "Orders");
      case ACCOUNT:
        return label(canonical.labelKey(), "Account");
      case COMPANY_RESEARCH:
        return label(canonical.labelKey(), "Company");
      case DIAGNOSTICS:
        return label(canonical.labelKey(), "Diagnostics");
      default:
        throw new IllegalStateException("unsupported workspace: " + workspace);
    }
  }

  String workspaceNavigationLabel(WorkspaceId workspace) {
    if (workspace == WorkspaceId.INSTRUMENT) {
      return label("sxb.ui.nav.instrument_short", "Trade");
    }
    if (workspace == WorkspaceId.COMPANY_RESEARCH) {
      return label("sxb.ui.nav.company_short", "Company");
    }
    return workspaceLabel(workspace);
  }

  static WorkspaceId parseWorkspace(String id) {
    for (WorkspaceId workspace : WorkspaceId.navigationOrder()) {
      if (workspace.id().equals(id)) {
        return WorkspaceId.canonicalForNavigation(workspace);
      }
    }
    throw new IllegalArgumentException("unknown workspace id: " + id);
  }

  static <T> List<T> limited(List<T> values, int maximum) {
    if (values.size() <= maximum) {
      return values;
    }
    return new ArrayList<T>(values.subList(0, maximum));
  }
}
