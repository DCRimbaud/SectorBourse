/*
 * 职责：持有一次交易终端打开期间的会话状态、只读投影缓存、核心输入动作和交易命令提交。
 * 输入/输出：读取已提交经济与运行时快照，经窄命令端口提交预览/订单/钱包/分红动作，并向宿主回调请求刷新。
 * 不变量：命令只引用最近连贯的已提交快照；预览无效或刷新失败时禁用写入；内核确认前不乐观改资产。
 * 线程/生命周期：依赖、缓存和命令只允许战役主线程访问；关闭后由入口清理，不保存跨会话静态状态。
 * 持久化/ABI：不直接写存档或账本；只通过命令端口和只读 provider 接触运行时与保存状态。
 * 已知限制：保留 main 线程同步刷新和既有权重分页口径；真实 IME、点击与保存副作用仍需实机验证。
 * 最近修改：2026-12-23。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.awt.Color;
import java.io.Serializable;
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
import java.util.UUID;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.StarsectorCampaignStartSettings;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.StarsectorCompanySettings;
import org.sectorbourse.adapters.starsector.StarsectorOrderSettings;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.market.StarsectorIndustryDisruptionValuationPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.adapters.starsector.observation.GameCommodityObservation;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameIndustryObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.settings.CompanyDisplayNameSettings;
import org.sectorbourse.adapters.starsector.settings.StockOnlyProductScopeV1;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.trading.OrderTicketQuantityProjectionV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorMarketReturnPresentationProjectionV1.ViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingNavigationViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeRevisionPortV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.contracts.company.CompanyAggregationKindV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCatalogIdentityModeV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyCategoryResolverV1;
import org.sectorbourse.contracts.company.CompanyDisplayNameOverridesV1;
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
import org.sectorbourse.contracts.order.AdvancedOrderSpecV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.MarginLongPreviewV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationGapReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationQueryV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.MarketPeriodReferencePricePortV1;
import org.sectorbourse.contracts.runtime.NpcEquityBootstrapValuationPolicyV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementReasonCodeV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementResultV1;
import org.sectorbourse.contracts.settlement.TerminationSettlementStatusV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.ui.CampaignPauseIntentV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.CompanySearchStateV1;
import org.sectorbourse.ui.CreditAmountFormatterPortV1;
import org.sectorbourse.ui.MarketPerformancePeriodV1;
import org.sectorbourse.ui.NavigationState;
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
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

/**
 * 交易终端会话状态与核心输入控制器。
 *
 * <p>控制器持有运行时/商品/分红只读缓存、票据与退出计划草稿、筛选选择、图表视口和命令递进序号。视图布局与 OpenGL/retained 绘制留在 {@link
 * TradingTerminalDialogPlugin}，通过 {@link UiHooks} 接收刷新请求；控制器不绘制控件。
 *
 * <p>最近一次展示的已提交运行时快照也是命令代际来源。内核确认发布前，控制器不维护第二份乐观投资组合，也不合成成交。
 */
final class TradingTerminalSessionController {

  static final Logger LOG = Logger.getLogger(TradingTerminalDialogPlugin.class);
  static final int RUNTIME_READ_UNAVAILABLE = 0;
  static final int RUNTIME_READ_FAILED = 1;
  static final int RUNTIME_READ_AVAILABLE = 2;

  static final String WATCHLIST_MEMORY_KEY = "$sector_bourse.ui.watchlist.v1";

  static final String MARKET_PERIOD_MEMORY_KEY = "$sector_bourse.ui.market_period.v1";

  static final StarsectorStockRiskLiquidationPriceProjectionV1 LIQUIDATION_PRICE_ESTIMATOR =
      StarsectorStockRiskLiquidationPriceProjectionV1.INSTANCE;

  static final StarsectorCashSellableQuantityProjectionV1 CASH_SELLABLE_QUANTITY_PROJECTION =
      StarsectorCashSellableQuantityProjectionV1.INSTANCE;

  static final StarsectorHoldingPriceDisplayProjectionV1 HOLDING_PRICE_DISPLAY_PROJECTION =
      StarsectorHoldingPriceDisplayProjectionV1.INSTANCE;

  static final StarsectorPlayerNumericInputV1 PLAYER_NUMERIC_INPUT =
      StarsectorPlayerNumericInputV1.INSTANCE;

  static final StarsectorMarketPerformancePeriodProjectionV1 MARKET_PERFORMANCE_PERIOD_PROJECTION =
      StarsectorMarketPerformancePeriodProjectionV1.INSTANCE;

  static final OrderTicketQuantityProjectionV1 ORDER_TICKET_QUANTITY_PROJECTION =
      OrderTicketQuantityProjectionV1.INSTANCE;

  static final StarsectorMarketReturnPresentationProjectionV1
      MARKET_RETURN_PRESENTATION_PROJECTION =
          StarsectorMarketReturnPresentationProjectionV1.INSTANCE;

  static final long ECONOMY_SNAPSHOT_REFRESH_INTERVAL_NANOS = 2_000_000_000L;

  static final int PRODUCT_QUOTE_HISTORY_DAYS = 365;

  static final int MAX_RENDERED_WATCHLIST_ROWS = 64;

  /** 风险时间线在玩家界面最多显示的事件数；只限制视口，不截断业务事实。 */
  static final int RISK_TIMELINE_MAX_EVENTS = 20;

  static final int POSITION_CLOSE_MIN_PERCENT = 1;

  static final int POSITION_CLOSE_MAX_PERCENT = 100;

  static final String OPTION_REFRESH = "sxb.refresh";

  static final String OPTION_CLOSE = "sxb.close";

  static final String OPTION_BUY_ONE = "sxb.buy.one";

  static final String OPTION_BUY_TEN = "sxb.buy.ten";

  static final String OPTION_SELL_ONE = "sxb.sell.one";

  static final String OPTION_SELL_TEN = "sxb.sell.ten";

  static final String OPTION_LIMIT_BUY_ONE = "sxb.limit.buy.one";

  static final String OPTION_LIMIT_SELL_ONE = "sxb.limit.sell.one";

  static final String OPTION_STOP_SELL_ONE = "sxb.stop.sell.one";

  static final String OPTION_CUSTOM_MARKET_BUY = "sxb.custom.market.buy";

  static final String OPTION_CUSTOM_MARKET_SELL = "sxb.custom.market.sell";

  static final String OPTION_CUSTOM_LIMIT_BUY = "sxb.custom.limit.buy";

  static final String OPTION_CUSTOM_LIMIT_SELL = "sxb.custom.limit.sell";

  static final String OPTION_CUSTOM_STOP_SELL = "sxb.custom.stop.sell";

  static final String OPTION_DEPOSIT_ONE_THOUSAND = "sxb.wallet.deposit.1000";

  static final String OPTION_WITHDRAW_ONE_THOUSAND = "sxb.wallet.withdraw.1000";

  static final String OPTION_CUSTOM_DEPOSIT = "sxb.wallet.deposit.custom";

  static final String OPTION_CUSTOM_WITHDRAW = "sxb.wallet.withdraw.custom";

  static final String OPTION_INLINE_DEPOSIT = "sxb.wallet.deposit.inline";

  static final String OPTION_INLINE_WITHDRAW = "sxb.wallet.withdraw.inline";

  static final String OPTION_TOGGLE_TIME_IN_FORCE = "sxb.order.time_in_force.toggle";

  static final String OPTION_SELL_ALL_MARKET = "sxb.sell_all.market";

  static final String OPTION_SELL_ALL_LIMIT = "sxb.sell_all.limit";

  static final String OPTION_STOP_ALL = "sxb.stop_all";

  static final String OPTION_SETTLE_TERMINATION = "sxb.termination.settle";

  static final String OPTION_TICKET_BUY = "sxb.ticket.side.buy";

  static final String OPTION_TICKET_SELL = "sxb.ticket.side.sell";

  static final String OPTION_TICKET_MARGIN_TOGGLE = "sxb.ticket.financing.toggle";

  static final String OPTION_TICKET_SHORT = "sxb.ticket.short";

  static final String OPTION_TICKET_COVER = "sxb.ticket.cover";

  static final String OPTION_TICKET_CYCLE_MODE = "sxb.ticket.mode.cycle";

  static final String OPTION_TICKET_MODE_MARKET = "sxb.ticket.mode.market";

  static final String OPTION_TICKET_MODE_LIMIT = "sxb.ticket.mode.limit";

  static final String OPTION_TICKET_MODE_STOP = "sxb.ticket.mode.stop";

  static final String OPTION_TICKET_TIF_DAY = "sxb.ticket.tif.day";

  static final String OPTION_TICKET_TIF_GTC = "sxb.ticket.tif.gtc";

  static final String OPTION_TICKET_AUTO_BATCH = "sxb.ticket.auto_batch";

  static final String OPTION_TICKET_CANCEL_AUTO_BATCH = "sxb.ticket.auto_batch.cancel";

  static final String OPTION_TICKET_FILL_QUANTITY = "sxb.ticket.quantity.fill";

  static final String OPTION_TICKET_QUANTITY_EDIT = "sxb.ticket.quantity.edit";

  static final String OPTION_TICKET_QUANTITY_MINUS = "sxb.ticket.quantity.minus";

  static final String OPTION_TICKET_QUANTITY_PLUS = "sxb.ticket.quantity.plus";

  static final String OPTION_TICKET_PRICE_EDIT = "sxb.ticket.price.edit";

  static final String OPTION_TICKET_PRICE_LAST = "sxb.ticket.price.last";

  static final String OPTION_TICKET_PRICE_MINUS = "sxb.ticket.price.minus";

  static final String OPTION_TICKET_PRICE_PLUS = "sxb.ticket.price.plus";

  static final String OPTION_TICKET_PREVIEW = "sxb.ticket.preview";

  static final String OPTION_TOGGLE_CAMPAIGN_PAUSE = "sxb.workstation.pause.toggle";

  static final String OPTION_POSITION_EXIT_PLAN = "sxb.position.exit_plan";

  static final String OPTION_EXIT_PLAN_MODE_PREFIX = "sxb.exit.plan.mode.";

  static final String OPTION_EXIT_PLAN_BASIS_PREFIX = "sxb.exit.plan.basis.";

  static final String OPTION_EXIT_PLAN_PRICE_EDIT = "sxb.exit.plan.price.edit";

  static final String OPTION_EXIT_PLAN_PERCENT_EDIT = "sxb.exit.plan.percent.edit";

  static final String OPTION_EXIT_PLAN_DISTANCE_PREFIX = "sxb.exit.plan.distance.";

  static final String OPTION_EXIT_PLAN_TIF_DAY = "sxb.exit.plan.tif.day";

  static final String OPTION_EXIT_PLAN_TIF_GTC = "sxb.exit.plan.tif.gtc";

  static final String OPTION_EXIT_PLAN_APPLY = "sxb.exit.plan.apply";

  static final String OPTION_EXIT_PLAN_CANCEL = "sxb.exit.plan.cancel";

  static final String OPTION_POSITION_CLOSE = "sxb.position.close";

  static final String OPTION_POSITION_CLOSE_RATIO_PREFIX = "sxb.position.close.ratio.";

  static final String OPTION_CHART_LINE = "sxb.chart.line";

  static final String OPTION_CHART_CANDLE = "sxb.chart.candle";

  static final String OPTION_CHART_RESET = "sxb.chart.reset";

  static final String OPTION_CHART_FOLLOW = "sxb.chart.follow";

  static final String OPTION_CHART_PERIOD_CYCLE = "sxb.chart.period.cycle";

  static final String OPTION_CHART_PERIOD_PREFIX = "sxb.chart.period.";

  static final String OPTION_CHART_INDICATOR_CYCLE = "sxb.chart.indicator.cycle";

  static final String OPTION_CHART_VOLUME = "sxb.chart.indicator.volume";

  static final String OPTION_CHART_MACD = "sxb.chart.indicator.macd";

  static final String OPTION_CHART_KDJ = "sxb.chart.indicator.kdj";

  static final String OPTION_CHART_MODE_CYCLE = "sxb.chart.mode.cycle";

  static final String OPTION_CHART_RANGE_PREFIX = "sxb.chart.range.";

  static final String OPTION_CHART_RANGE_1M = OPTION_CHART_RANGE_PREFIX + "1m";

  static final String OPTION_CHART_RANGE_3M = OPTION_CHART_RANGE_PREFIX + "3m";

  static final String OPTION_CHART_RANGE_1Y = OPTION_CHART_RANGE_PREFIX + "1y";

  static final String OPTION_CHART_RANGE_ALL = OPTION_CHART_RANGE_PREFIX + "all";

  static final String OPTION_ASSET_FILTER_PREFIX = "sxb.asset.filter.";

  static final String OPTION_MARKET_SORT_CHANGE = "sxb.market.sort.change";

  static final String OPTION_MARKET_SORT_MARKET_CAP = "sxb.market.sort.market_cap";

  static final String OPTION_MARKET_GROUP_FACTION = "sxb.market.group.faction";

  static final String OPTION_MARKET_PERIOD_CYCLE = "sxb.market.period.cycle";

  static final String OPTION_MARKET_SCREENER_VIEW_PREFIX = "sxb.market.screener.view:";

  static final String OPTION_MARKET_SCREENER_PREVIOUS = "sxb.market.screener.page.previous";

  static final String OPTION_MARKET_SCREENER_NEXT = "sxb.market.screener.page.next";

  static final String OPTION_MARKET_SCREENER_CLEAR_SECTOR = "sxb.market.screener.clear_sector";

  static final String OPTION_MARKET_SCREENER_SECTOR_PREFIX = "sxb.market.screener.sector:";

  static final String OPTION_MARKET_SCREENER_SELECT_PREFIX = "sxb.market.screener.select:";

  static final String OPTION_COMPANY_SEARCH_APPLY = "sxb.company.search.apply";

  static final String OPTION_COMPANY_FACTION_CYCLE = "sxb.company.faction.cycle";

  static final String OPTION_COMPANY_INDUSTRY_CYCLE = "sxb.company.industry.cycle";

  static final String OPTION_COMPANY_STATUS_CYCLE = "sxb.company.status.cycle";

  static final String OPTION_COMPANY_CLEAR_FILTERS = "sxb.company.filters.clear";

  static final String OPTION_SELECT_CATALOG_COMPANY_PREFIX = "sxb.select-company-catalog:";

  static final String OPTION_ORDER_FILTER_CYCLE = "sxb.orders.filter.cycle";

  static final String OPTION_ORDER_HISTORY_TOGGLE = "sxb.orders.history.toggle";

  static final String OPTION_SELECT_ORDER_PREFIX = "sxb.order.select.";

  static final String OPTION_ACCOUNT_ACTIVITY_PREFIX = "sxb.account.activity:";

  static final String OPTION_ACCOUNT_ACTIVITY_PREVIOUS = "sxb.account.activity.page.previous";

  static final String OPTION_ACCOUNT_ACTIVITY_NEXT = "sxb.account.activity.page.next";

  static final String OPTION_COMPANY_NEWS_PREVIOUS = "sxb.company.news.page.previous";

  static final String OPTION_COMPANY_NEWS_NEXT = "sxb.company.news.page.next";

  static final String OPTION_MARKET_PREVIOUS_PAGE = "sxb.market.page.previous";

  static final String OPTION_MARKET_NEXT_PAGE = "sxb.market.page.next";

  static final String OPTION_WATCHLIST_TOGGLE = "sxb.watchlist.toggle";

  static final String OPTION_CANCEL_PREFIX = "sxb.cancel:";

  static final String OPTION_SELECT_MARKET_PREFIX = "sxb.select-market:";

  static final String OPTION_SELECT_COMMODITY_PREFIX = "sxb.select-commodity:";

  static final String OPTION_COMMODITY_QUANTITY_EDIT = "sxb.commodity.quantity.edit";

  static final String OPTION_COMMODITY_PREVIEW_OPEN = "sxb.commodity.preview.open";

  static final String OPTION_COMMODITY_PREVIEW_CLOSE = "sxb.commodity.preview.close";

  static final String OPTION_COMMODITY_CONFIRM = "sxb.commodity.confirm";

  static final String OPTION_COMMODITY_CANCEL_DRAFT = "sxb.commodity.draft.cancel";

  static final String OPTION_DIVIDEND_PAY_PREFIX = "sxb.dividend.pay:";

  static final String OPTION_DIVIDEND_CONFIRM = "sxb.dividend.confirm";

  static final String OPTION_DIVIDEND_CANCEL = "sxb.dividend.cancel";

  static final String OPTION_WORKSPACE_PREFIX = "sxb.workspace:";

  static final String OPTION_WORKSPACE_BACK = "sxb.workspace.back";

  static final String OPTION_TOGGLE_INSPECTOR = "sxb.inspector.toggle";

  static final String OPTION_EXPORT_DIAGNOSTICS = "sxb.diagnostic.export";

  static final String OPTION_COMPANY_MIGRATION_REVIEW = "sxb.company.migration.review";

  static final String OPTION_COMPANY_MIGRATION_CONFIRM = "sxb.company.migration.confirm";

  static final String OPTION_COMPANY_MIGRATION_REFRESH = "sxb.company.migration.refresh";

  static final String OPTION_COMPANY_MIGRATION_CLOSE = "sxb.company.migration.close";

  static final String OPTION_TEST_PREFIX = "sxb.test:";

  final TerminalSnapshotProvider snapshotProvider;

  final TradingSessionProvider runtimeProvider;

  final TradingCommandProvider commandProvider;

  final PersistenceStatusProvider persistenceStatusProvider;

  final CompanyCatalogMigrationUiPort companyCatalogMigrationPort;

  final TerminalLocalization localization;

  final CompanyDisplayNameOverridesV1 companyDisplayNames;

  /** 运行时公司目录；目录缺失时为空索引，不阻断终端。 */
  final CompanyCatalogV1 companyCatalog;

  /** 当前终端会话冻结的产品范围开关；随控制器生命周期释放，不跨战役共享。 */
  final boolean stockOnlyProductScope;

  final StarsectorCompanyCatalogInstrumentEligibilityV1 companyCatalogEligibility;

  final CreditAmountFormatterPortV1 creditAmountFormatter;

  final TerminalDisplaySettingsV1 displaySettings;

  final TerminalUiRuntimeLog uiRuntimeLog;

  StarsectorCampaignDiagnosticsV1 campaignDiagnostics;

  final TerminalTradingSettingsV1 tradingSettings;

  final TerminalTestToolHost testTools;

  final Optional<ProductQuoteUiProvider> productQuoteProvider;

  final Optional<DividendUiProvider> dividendUiProvider;

  final Optional<DividendPaymentUiCommandPort> dividendCommandPort;

  Optional<GameEconomySnapshot> snapshot;

  long lastEconomySnapshotRefreshNanos = System.nanoTime();

  /** 最近一次刷新周期读取的商品报价；只由 provider 替换，不按点击重建。 */
  Optional<ProductQuoteUiProvider.ProductQuoteUiViewV1> productQuoteView = Optional.empty();

  /** 当前报价视图的历史样本归属；选择变化而新视图未到时禁止复用上一商品日线。 */
  ProductQuoteUiProvider.ProductQuoteKeyV1 productQuoteViewHistoryKey;

  /** 当前选中商品；只在商品筛选页有意义。 */
  ProductQuoteUiProvider.ProductQuoteKeyV1 selectedCommodityKey;

  /** 当前报价视图与所选商品共用的一份查找结果，避免稳态逐帧扫描报价表并分配键对象。 */
  ProductQuoteUiProvider.ProductQuoteUiViewV1 selectedCommodityQuoteView;

  ProductQuoteUiProvider.ProductQuoteKeyV1 selectedCommodityQuoteKey;

  ProductQuoteUiProvider.ProductQuoteV1 selectedCommodityQuoteValue;

  boolean selectedCommodityQuoteResolved;

  /** 请求下一个刷新节拍重新读取商品报价，不在按钮事件内调用 native。 */
  boolean productQuoteRefreshRequested;

  /** 商品报价读取失败或为空时使用的明确状态；null 表示正常。 */
  String productQuoteReadError;

  /** 商品名称来源快照，避免每次刷新重复扫描同一经济快照。 */
  GameEconomySnapshot productNameSnapshot;

  Map<String, String> productDisplayNames = Collections.emptyMap();

  /** 商品 typed trade 的当前数量草稿；不保存价格或合约正文。 */
  String commodityQuantityDraft = "1";

  /** 已通过 Rust preview 的商品动作；确认前不提交账本或持仓。 */
  Optional<LiveRuntimeClientV1.CommodityTradePreviewV1> commodityPreview = Optional.empty();

  /** 当前 preview 是否为 FIFO 平仓。 */
  boolean commodityPreviewClose;

  /** 正在等待 Rust 回执时禁止重复提交。 */
  boolean commodityCommandInFlight;

  /** 最近一次商品动作的已提交回执或明确失败。 */
  String commodityActionMessage;

  boolean commodityActionMessageError;

  /** 商品 book 只读投影及其读取 fence，避免每个 UI 事件重复访问 native。 */
  Optional<LiveRuntimeClientV1.CommodityBookViewV1> commodityBook = Optional.empty();

  String commodityBookIdentity;

  long commodityBookAuthoritySequence = -1L;

  String commodityBookReadError;

  boolean commodityBookRefreshRequested;

  /** 最近一次已提交分红视图的展示投影。 */
  Optional<DividendUiPresenterV1.ProjectionV1> dividendProjection = Optional.empty();

  /** 请求下一个刷新节拍重新读取分红视图。 */
  boolean dividendRefreshRequested;

  /** 分红读取为空时的明确状态。 */
  String dividendReadError;

  /** 已选择但尚未确认的支付 claim；只存在于 UI 内存。 */
  String pendingDividendClaimId;

  /** 最近一次分红支付动作反馈。 */
  String dividendActionMessage;

  /** 最近一次分红支付反馈是否为错误。 */
  boolean dividendActionMessageError;

  // SXB-DESIGN: 命令只从最后一次连贯的已提交运行时快照构造。刷新失败会用空值替换该快照并禁用
  // 交易选项，而不是继续允许基于过期代际、订单版本或市场 tick 写入。
  Optional<CommittedSnapshotV1> runtimeSnapshot = Optional.empty();

  /**
   * 最近一次成功读取的展示快照。
   *
   * <p>临时读取失败时保留该快照避免整页闪空；所有写入路径仍只使用 {@link #runtimeSnapshot}， 并在顶部明确显示只读过期状态。
   */
  Optional<CommittedSnapshotV1> displayRuntimeSnapshot = Optional.empty();

  /** 最近一次权威读取失败的稳定短码；只用于过期只读检查器，不参与命令或存档。 */
  String lastRuntimeFailureCode;

  /** 最近一次轻量运行时修订键；只用于避免无变化时读取完整快照。 */
  String committedRuntimeRevision;

  /** 与最近已提交读取快照配对的实时运行时。 */
  Optional<TradingRuntimeSessionV1> renderedRuntime = Optional.empty();

  /** 与最近展示快照配对的运行时；仅用于名称、公司和物料元数据展示。 */
  Optional<TradingRuntimeSessionV1> displayRuntime = Optional.empty();

  /** 同一快照和所选标的复用的风险账户投影，避免文本回退与面板重复读取借券。 */
  CommittedSnapshotV1 riskProjectionSnapshot;

  TradingRuntimeSessionV1 riskProjectionRuntime;

  String riskProjectionInstrumentId;

  RiskAccountProjectionReadViewV1 riskProjectionCache;

  /** 同一已提交快照复用的风险与订单事件时间线。 */
  CommittedSnapshotV1 riskTimelineSnapshot;

  RiskEventTimelineViewV1 riskTimelineCache;

  /** 同一已提交快照复用的公司展示索引。 */
  CommittedSnapshotV1 instrumentMetadataSnapshot;

  TradingRuntimeSessionV1 instrumentMetadataRuntime;

  Map<String, CompanyLifecycleStateV1> companyByInstrumentId = Collections.emptyMap();

  /** 当前经济快照对应的公司财务来源投影缓存；只随快照或游戏日变化重建。 */
  String companyFinancialProjectionClassificationHash;

  long companyFinancialProjectionDay = Long.MIN_VALUE;

  boolean companyFinancialProjectionCatalogMode;

  Map<String, EconomyCompanyProjectionV1> companyFinancialProjectionByInstrument =
      Collections.emptyMap();

  /** Rust 公司财务与估值结果只按当前快照/运行时/标的/价格缓存一次。 */
  CommittedSnapshotV1 companyValuationSnapshot;

  TradingRuntimeSessionV1 companyValuationRuntime;

  String companyValuationInstrumentId;

  Price companyValuationCurrentPrice;

  Optional<CompanyValuationReadViewV1> companyValuationCache = Optional.empty();

  /** 同一经济快照下的公司期限化停产现金流投影缓存。 */
  Map<String, IndustryDisruptionProjectionV1> companyDisruptionProjectionByInstrument =
      Collections.emptyMap();

  /** 当前 committed 展示快照对应的完整历史新闻档案缓存。 */
  CommittedSnapshotV1 companyNewsArchiveSnapshot;

  TradingRuntimeSessionV1 companyNewsArchiveRuntime;

  CompanyNewsArchiveSnapshotV1 companyNewsArchive = new CompanyNewsArchiveSnapshotV1();

  /** 玩家显式改变筛选、排序或自选集合时，才允许重排并重建市场控件。 */
  boolean marketRegionRebuildRequested;

  /** 背景纹理失败只记录一次，避免每帧刷日志。 */
  /** 紧凑视口右侧检查器是否展开；宽屏始终常驻。 */
  boolean workstationInspectorOpen = true;

  CompanyResearchSectionV1 companyResearchSection = CompanyResearchSectionV1.OVERVIEW;

  String companyResearchSelectionKey = "";

  int companyNewsPage;

  MarketScreenerContentV1.ViewV1 marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;

  int marketScreenerPage;

  String marketSectorFilter;

  /** 原生工作站是否可用；失败时保留文本选项回退。 */
  boolean nativeWorkstation;

  /** 页签切换只在下一帧重建，避免从旧控件事件回调中拆除当前面板树。 */
  boolean workstationRebuildPending;

  /** 终端内的显式暂停意图；打开和关闭本身不得改变它。 */
  CampaignPauseIntentV1 campaignPauseIntent;

  /** 用于在 advance 中检测 ESC 的按下边沿。 */
  boolean escapeWasDown;

  /** 当前终端会话性能报告的稳定会话标识。 */
  String performanceSessionId = "";

  /** 性能报告在关闭时只写一次，报告失败不得阻断关闭。 */
  boolean performanceReportWritten;

  /** 原生票据当前买卖方向。 */
  TicketSide ticketSide = TicketSide.BUY;

  /** 原生票据当前执行模式。 */
  TicketMode ticketMode = TicketMode.MARKET;

  /** 原生买入票据当前使用现金、保证金多头、开空或回补。 */
  TicketFinancing ticketFinancing = TicketFinancing.CASH;

  /** 当前保证金多头票据选择的逐单杠杆。 */
  MarginLeverageV1 ticketMarginLeverage = MarginLeverageV1.defaults();

  /** 当前票据上下文对应的最近一次只读保证金预览。 */
  MarginLongPreviewV1 ticketMarginPreview;

  /** 当前票据是否由仓位卡的平仓动作生成；只改变草稿语义，不代表已提交订单。 */
  boolean ticketCloseMode;

  /** 仓位卡平仓比例草稿；拖动只更新本地展示，松开后才生成订单草稿。 */
  int positionClosePercentageDraft = POSITION_CLOSE_MAX_PERCENT;

  /** 保证金预览缓存键；只包含票据输入、已提交市场证据和杠杆。 */
  String ticketMarginPreviewKey;

  /** “全部”最大可买缓存；与当前输入数量无关，避免无效草稿阻断容量查询。 */
  long ticketMarginMaximumBuyQuantity = -1L;

  /** “全部”最大可买缓存键；覆盖代际、市场 tick、票据类型、参考价和杠杆。 */
  String ticketMarginMaximumBuyQuantityKey;

  /** 订单预占策略在终端生命周期内稳定；避免每次绘制重新解析设置。 */
  OrderReservationPolicyV1 cashReservationPolicy;

  /** 当前已提交价格图表模式。 */
  ChartMode chartMode = ChartMode.CANDLE;

  /** 当前图表周期。 */
  PriceChartPeriodV1 chartPeriod = PriceChartPeriodV1.DAY;

  PriceChartPeriodV1 chartPeriodSlideFrom;

  long chartPeriodSlideStartNanos = Long.MIN_VALUE;

  /** 当前图表副图指标。 */
  PriceChartIndicatorV1 chartIndicator = PriceChartIndicatorV1.MACD;

  /** 是否显示与价格来自同一已提交快照的模型市场活动量。 */
  boolean chartVolumeVisible = true;

  /** 自选列表；资产筛选和排序只改变视图，不修改市场状态。 */
  final Set<String> watchlistInstrumentIds = new LinkedHashSet<String>();

  AssetFilter assetFilter = AssetFilter.WATCHLIST;

  AssetFilter assetFilterSlideFrom;

  long assetFilterSlideStartNanos = Long.MIN_VALUE;

  MarketSort marketSort = MarketSort.CHANGE;

  /** 是否按势力分区稳定排序；不改变标的集合，也不写入持久化状态。 */
  boolean marketGroupByFaction;

  /** 行情监控的零基页码；只在当前筛选和排序结果内移动。 */
  int marketPage;

  /** 左侧行情表当前显示的收益周期。 */
  MarketPerformancePeriodV1 marketPerformancePeriod = MarketPerformancePeriodV1.WEEK;

  /** 公司研究列表页码；与行情表页码独立。 */
  int companyListPage;

  /** 公司研究列表的搜索和独立势力/行业筛选；不修改行情页状态。 */
  CompanySearchStateV1 companySearchState = new CompanySearchStateV1();

  String companyFactionFilterId;

  String companyIndustryFilterId;

  InstrumentLifecycle companyStatusFilter;

  /** 订单页只筛选已提交活动委托；终态订单不会伪造为当前可撤委托。 */
  OrderFilter orderFilter = OrderFilter.ALL;

  /** true 时订单主表展示只读终态历史；撤单动作仍只接受活动订单。 */
  boolean terminalOrderHistory;

  String selectedOrderId;

  /** 账户活动托盘在 committed 账本流水、成交和派生风险事件之间切换。 */
  AccountActivityMode accountActivityMode = AccountActivityMode.LEDGER;

  /** 账户活动当前零基页码；所有模式共享，但切换模式时回到第一页。 */
  int accountActivityPage;

  /** 交易与订单页共用底部活动托盘页签。 */
  /** 当前价格图表的只读可见窗口。 */
  PriceChartViewportV1 chartViewport = PriceChartViewportV1.initial(0);

  /** 当前图表价格轴的独立缩放视口；只改变本地显示范围。 */
  PriceChartPriceViewportV1 chartPriceViewport = PriceChartPriceViewportV1.initial();

  /** 最近一次显式选择的纯视口范围预设；手动缩放/平移后清空。 */
  String chartViewportPreset;

  /** 十字光标是否位于图表内。 */
  boolean chartCrosshairVisible;

  /** 十字光标的宿主坐标和对应价格。 */
  float chartCrosshairX;

  float chartCrosshairY;

  /** 十字光标命中的采样 K 线读数；没有命中时为 -1。 */
  int chartHoveredCandleIndex = -1;

  long chartHoverOpenRaw;

  long chartHoverHighRaw;

  long chartHoverLowRaw;

  long chartHoverCloseRaw;

  /** 图表拖动状态。 */
  boolean chartDragActive;

  /** 上一帧图表拖动指针 X；使用绝对坐标差分，避免窗口失焦后累积 Mouse.getDX()。 */
  float chartDragLastPointerX;

  String chartViewInstrumentId;

  /** 自选列表是否已按当前存档初始化，避免玩家清空后再次自动填充。 */
  boolean watchlistInitialized;

  /** 详情标题的行业商品后缀只随经济快照、公司状态和语言变化。 */
  GameEconomySnapshot businessTitleSnapshot;

  final Map<String, String> businessTitleCache = new LinkedHashMap<String, String>();

  /** 同一不可变运行时快照、标的和周期复用的周期投影缓存。 */
  CommittedSnapshotV1 chartProjectionSnapshot;

  /** 同一不可变运行时快照和标的复用的按需价格历史源。 */
  CommittedSnapshotV1 chartHistorySnapshot;

  String chartHistoryInstrumentId;

  List<CommittedPriceSampleV1> chartHistoryCache = Collections.emptyList();

  /** 稳定报价面板的当日区间缓存，按同一 committed snapshot 和标的复用。 */
  CommittedSnapshotV1 directPriceHistorySnapshot;

  String directPriceHistoryInstrumentId;

  List<CommittedPriceSampleV1> directPriceHistoryCache = Collections.emptyList();

  /** 同一周期、运行时实例和市场日内缓存可见标的参考价，避免重复读取历史。 */
  MarketPerformancePeriodV1 periodReturnCachePeriod;

  TradingRuntimeSessionV1 periodReturnCacheRuntime;

  long periodReturnCacheDay = Long.MIN_VALUE;

  /** 缓存 Rust 已计算完成的周期收益摘要；键只包含已提交标的。 */
  Map<String, ViewV1> periodReturnSummaries = Collections.emptyMap();

  final MarketPeriodReferencePricePortV1 periodReturnProjection =
      new StarsectorMarketPeriodReturnProjectionPortV1();

  String chartProjectionInstrumentId;

  PriceChartPeriodV1 chartProjectionPeriod;

  List<PriceChartProjectedSeriesV1.CandleV1> chartProjectionCache = Collections.emptyList();

  /** 商品日线投影只依赖同一不可变报价视图、所选商品键和周期。 */
  ProductQuoteUiProvider.ProductQuoteUiViewV1 commodityChartProjectionView;

  ProductQuoteUiProvider.ProductQuoteKeyV1 commodityChartProjectionKey;

  PriceChartPeriodV1 commodityChartProjectionPeriod;

  List<PriceChartProjectedSeriesV1.CandleV1> commodityChartProjectionCache =
      Collections.emptyList();

  /** 同一可见蜡烛列表、窗口和副图指标复用的 MA/指标投影。 */
  List<PriceChartProjectedSeriesV1.CandleV1> chartRenderSource;

  int chartRenderStartIndex = -1;

  int chartRenderEndIndex = -1;

  PriceChartIndicatorV1 chartRenderIndicator;

  PriceChartRenderSeriesV1 chartRenderSeries;

  /** 同一运行时快照和标的复用的覆盖线投影。 */
  CommittedSnapshotV1 chartOverlaySnapshot;

  String chartOverlayInstrumentId;

  int chartOverlayPointCount = -1;

  long chartOverlayTick = Long.MIN_VALUE;

  PriceChartPeriodV1 chartOverlayPeriod;

  List<PriceChartOverlayProjectionV1.OverlayV1> chartOverlayCache = Collections.emptyList();

  /** 公开事件标记与当前图表 committed 快照和可见窗口绑定。 */
  CommittedSnapshotV1 chartEventSnapshot;

  String chartEventInstrumentId;

  PriceChartPeriodV1 chartEventPeriod;

  int chartEventStartIndex = -1;

  int chartEventEndExclusive = -1;

  List<PriceChartEventMarkerProjectionV1.MarkerV1> chartEventMarkerCache = Collections.emptyList();

  /** 当前可见窗口、价格范围、轴刻度和均线文本各只保留一份派生结果。 */
  final ChartWindowMemoV1 chartWindowMemo = new ChartWindowMemoV1();

  final ChartPriceRangeMemoV1 chartPriceRangeMemo = new ChartPriceRangeMemoV1();

  final ChartAxisTickMemoV1 chartAxisTickMemo = new ChartAxisTickMemoV1();

  final ChartTextMemoV1 chartReadoutTextMemo = new ChartTextMemoV1();

  /** 商品图表图例文本随报价视图替换，不随悬停或绘制帧重新拼接。 */
  ProductQuoteUiProvider.ProductQuoteUiViewV1 commodityLegendView;

  String commodityLegendTextCache;

  /** 重建原生票据时保留的数量草稿。 */
  String orderQuantityDraft;

  /** 重建原生票据时保留的条件价草稿。 */
  String orderPriceDraft = "";

  /** 账户钱包自定义存取款的内联输入草稿。 */
  String walletDepositDraft;

  String walletWithdrawalDraft;

  /** 键盘数值覆盖层当前编辑的票据字段；为空时覆盖层关闭。 */
  NumericInputTarget numericInputTarget;

  /** 键盘数值输入当前草稿和可见错误。 */
  String numericInputDraft = "";

  String numericInputError;

  boolean exitPlanModalOpen;

  ExitPlanMode exitPlanMode = ExitPlanMode.TAKE_PROFIT;

  ExitPlanTriggerBasis exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;

  String exitPlanPriceDraft = "";

  String exitPlanPercentDraft = "10";

  int exitPlanQuantityPercentage = POSITION_CLOSE_MAX_PERCENT;

  int exitPlanTrailingDistanceBps = 500;

  String exitPlanError;

  boolean companyCatalogMigrationModalOpen;

  CompanyCatalogMigrationUiPort.PreviewV1 companyCatalogMigrationPreview;

  CompanyCatalogMigrationUiPort.ResultV1 companyCatalogMigrationResult;

  /** 最近一次请求市场时钟推进的目标日/日内 tick。 */
  long lastMarketClockDay = Long.MIN_VALUE;

  int lastMarketClockTick = -1;

  /** 中央下区是否显示已提交价格图表。 */
  boolean workstationChartVisible;

  /** 当前图表对应的品种标识。 */
  String workstationChartInstrumentId;

  /** 最近写入概要日志的快照指纹，避免重复读取对象造成日志刷屏。 */
  String lastLoggedSnapshotSummary;

  /** 图表分配宽度。 */
  float workstationChartWidth;

  /** 最近命令结果，等待下一次已提交刷新后展示。 */
  String feedback;

  /** feedback 是否表示拒绝、恢复或不可用状态。 */
  boolean feedbackError;

  /** 与 {@link System#nanoTime()} 组合生成 UI 命令标识的进程内序号。 */
  long commandSequence;

  /** 新提交票据使用的有效期策略。 */
  TimeInForce orderTimeInForce;

  /** 是否把票据拆成每日参与率受限的持久分批订单。 */
  boolean ticketAutoBatch;

  /** 当前已提交市场选择；首次读取前为空。 */
  String selectedInstrumentId;

  /** 公司目录候选选择；非空时公司页展示目录事实，但禁止进入交易路径。 */
  String selectedCatalogCompanyId;

  /** 页面本地导航状态，绝不写入经济存档。 */
  NavigationState navigation;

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
    uiRuntimeLog.flush();
    TerminalUiDiagnosticBundle.capture(
        campaignDiagnostics,
        "UI_WARNING",
        message,
        runtimeSnapshot.orElse(null),
        uiRuntimeLog.recentLines());
    if (failure == null) {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-UI-WARN", message);
    } else {
      SectorBourseDiagnosticLog.warn(LOG, "SXB-UI-WARN", message, failure);
    }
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

  private static boolean commodityQuoteMatchesKey(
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
    Optional<LiveRuntimeClientV1.CommodityBookViewV1> next =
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

  /** 返回当前选中商品的 LONG 持仓；不把其他商品或其他账户的持仓混入票据。 */
  Optional<LiveRuntimeClientV1.CommodityBookPositionV1> selectedCommodityPosition() {
    if (!commodityBook.isPresent() || selectedCommodityKey == null) {
      return Optional.empty();
    }
    for (LiveRuntimeClientV1.CommodityBookPositionV1 position : commodityBook.get().positions()) {
      if (position.side() == LiveRuntimeClientV1.CommodityPositionSideV1.LONG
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
      Optional<LiveRuntimeClientV1.CommodityTradePreviewV1> preview =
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
    Optional<LiveRuntimeClientV1.CommodityBookPositionV1> position = selectedCommodityPosition();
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
      Optional<LiveRuntimeClientV1.CommodityTradePreviewV1> preview =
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
    Optional<LiveRuntimeClientV1.CommodityTradePreviewV1> preview = commodityPreview;
    if (!preview.isPresent()) {
      setCommodityFeedback(
          productLabel(
              "sxb.ui.commodity.confirm_without_preview",
              "Review a commodity action before confirming.",
              "请先复核商品操作再确认。"),
          true);
      return;
    }
    LiveRuntimeClientV1.CommodityTradePreviewV1 checked = preview.get();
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
      Optional<LiveRuntimeClientV1.CommodityTradeResultV1> result =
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
    LiveRuntimeClientV1.CommodityBookViewV1 book = commodityBook.get();
    StringBuilder fingerprint = new StringBuilder(256);
    fingerprint
        .append(book.observation().sequence())
        .append('/')
        .append(commodityBookIdentity == null ? "" : commodityBookIdentity);
    for (LiveRuntimeClientV1.CommodityBookPositionV1 position : book.positions()) {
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

  void captureCampaignTimeState() {
    if (campaignPauseIntent != null || Global.getSector() == null) {
      return;
    }
    campaignPauseIntent = new CampaignPauseIntentV1(Global.getSector().isPaused());
  }

  boolean economySnapshotVisible() {
    return !stockOnlyProductScope
        || navigation.current() == WorkspaceId.COMPANY_RESEARCH
        || navigation.current() == WorkspaceId.DIAGNOSTICS;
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

  void openCompactInspector() {
    if (!workstationInspectorOpen) {
      workstationInspectorOpen = true;
      workstationRebuildPending = nativeWorkstation;
    }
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

  void selectCompanyListKey(String key) {
    if (key.startsWith("instrument:")) {
      selectInstrument(key.substring("instrument:".length()));
      return;
    }
    if (key.startsWith("catalog:")) {
      selectedCatalogCompanyId = key.substring("catalog:".length());
    }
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
    return limited(sortedMarketIdsForActiveFilter(snapshot), MAX_RENDERED_WATCHLIST_ROWS);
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
      for (String instrumentId : raw.split("\\n")) {
        if (!instrumentId.isEmpty()
            && watchlistInstrumentIds.size() < MAX_RENDERED_WATCHLIST_ROWS) {
          watchlistInstrumentIds.add(instrumentId);
        }
      }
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
      memory.set(
          WATCHLIST_MEMORY_KEY, String.join("\n", new TreeSet<String>(watchlistInstrumentIds)));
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

      private long marketCapProxy(String instrumentId) {
        FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
        if (market == null) {
          return 0L;
        }
        OptionalLong marketCap = companyMarketCapMinorUnits(instrumentId, market);
        return marketCap.isPresent() ? marketCap.getAsLong() : 0L;
      }

      private String factionGroupKey(String instrumentId) {
        CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
        return company == null ? "" : company.identity().factionId();
      }

      private double changeScore(String instrumentId) {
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
      NpcEquityBootstrapValuationPolicyV1 valuationPolicy =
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
              valuationPolicy.minimumMarketCapCredits(),
              valuationPolicy.maximumMarketCapCredits(),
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

  /** 当前历史源和半开索引窗口只保留一份可见切片。 */
  static final class ChartWindowMemoV1 {
    private List<PriceChartProjectedSeriesV1.CandleV1> source;
    private int startIndex = -1;
    private int endExclusive = -1;
    private List<PriceChartProjectedSeriesV1.CandleV1> visible = Collections.emptyList();
    private int buildCount;

    List<PriceChartProjectedSeriesV1.CandleV1> resolve(
        List<PriceChartProjectedSeriesV1.CandleV1> allCandles,
        int nextStartIndex,
        int nextEndExclusive) {
      if (source == allCandles
          && startIndex == nextStartIndex
          && endExclusive == nextEndExclusive) {
        return visible;
      }
      List<PriceChartProjectedSeriesV1.CandleV1> nextVisible =
          allCandles.subList(nextStartIndex, nextEndExclusive);
      source = allCandles;
      startIndex = nextStartIndex;
      endExclusive = nextEndExclusive;
      visible = nextVisible;
      buildCount++;
      return visible;
    }

    void clear() {
      source = null;
      startIndex = -1;
      endExclusive = -1;
      visible = Collections.emptyList();
    }

    int buildCountForTests() {
      return buildCount;
    }
  }

  /** 同一不可变副本、渲染序列和价格轴状态只保留一份价格范围。 */
  static final class ChartPriceRangeMemoV1 {
    private PriceChartRenderSeriesV1 series;
    private PriceChartPriceViewportV1 viewport;
    private PriceChartPriceViewportV1.RangeV1 range;
    private int buildCount;

    PriceChartPriceViewportV1.RangeV1 resolve(
        PriceChartPriceViewportV1 nextViewport, PriceChartRenderSeriesV1 nextSeries) {
      if (range != null && series == nextSeries && Objects.equals(viewport, nextViewport)) {
        return range;
      }
      PriceChartPriceViewportV1.RangeV1 nextRange =
          nextViewport.apply(nextSeries.renderMinimumRaw(), nextSeries.renderMaximumRaw());
      viewport = nextViewport;
      series = nextSeries;
      range = nextRange;
      buildCount++;
      return range;
    }

    void clear() {
      series = null;
      viewport = null;
      range = null;
    }

    int buildCountForTests() {
      return buildCount;
    }
  }

  /** 同一可见窗口只投影一次时间轴刻度。 */
  static final class ChartAxisTickMemoV1 {
    private List<PriceChartProjectedSeriesV1.CandleV1> source;
    private List<PriceChartAxisModelV1.AxisTickV1> ticks = Collections.emptyList();
    private boolean resolved;
    private int buildCount;

    List<PriceChartAxisModelV1.AxisTickV1> resolve(
        List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles) {
      if (resolved && source == visibleCandles) {
        return ticks;
      }
      List<PriceChartAxisModelV1.AxisTickV1> nextTicks = chartAxisTicks(visibleCandles);
      source = visibleCandles;
      ticks = nextTicks;
      resolved = true;
      buildCount++;
      return ticks;
    }

    void clear() {
      source = null;
      ticks = Collections.emptyList();
      resolved = false;
    }

    int buildCountForTests() {
      return buildCount;
    }
  }

  /** 按当前派生源只保存一份已格式化文本，避免指针移动时重复扫描指标数组。 */
  static final class ChartTextMemoV1 {
    private Object source;
    private String value;
    private int buildCount;

    boolean matches(Object nextSource) {
      return value != null && source == nextSource;
    }

    void store(Object nextSource, String nextValue) {
      source = nextSource;
      value = nextValue;
      buildCount++;
    }

    String value() {
      return value;
    }

    void clear() {
      source = null;
      value = null;
    }

    int buildCountForTests() {
      return buildCount;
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

  static List<PriceChartAxisModelV1.AxisTickV1> chartAxisTicks(
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles) {
    if (visibleCandles == null || visibleCandles.isEmpty()) {
      return Collections.emptyList();
    }
    return PriceChartAxisModelV1.project(
        visibleCandles, 0, visibleCandles.size(), Math.min(3, visibleCandles.size()));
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

  /** 详情标题中按真实商品数量排序的显示候选。 */
  private static final class CommodityDisplayCandidate {

    private final String label;

    private final long quantity;

    private CommodityDisplayCandidate(String label, long quantity) {
      this.label = label;
      this.quantity = quantity;
    }
  }

  /** 账户页使用的按工具聚合持仓摘要。 */
  static final class PositionAggregate {

    long units;

    long costMinor;

    boolean overflow;

    void add(CashTradingAccountReadViewV1.LotV1 position) {
      if (overflow) {
        return;
      }
      try {
        units = Math.addExact(units, position.signedQuantityUnits());
        costMinor =
            Math.addExact(
                costMinor,
                Math.multiplyExact(
                    position.costPerUnit().minorUnits(), position.signedQuantityUnits()));
      } catch (ArithmeticException failure) {
        overflow = true;
        units = Long.MIN_VALUE;
        costMinor = Long.MIN_VALUE;
      }
    }
  }

  /** 顶部行业宽度只使用显示层的加权涨跌，不进入交易或持久化状态。 */
  static final class SectorBreadthAccumulator {

    private final String name;

    private double deltaSum;

    private double previousSum;

    private boolean hasChange;

    private SectorBreadthAccumulator(String name) {
      this.name = name;
    }

    private void add(long deltaRaw, long previousRaw) {
      deltaSum += deltaRaw;
      previousSum += previousRaw;
      hasChange = true;
    }

    private double average() {
      return previousSum == 0d ? 0d : deltaSum / previousSum;
    }

    private boolean hasChange() {
      return hasChange;
    }
  }

  /** 单个行业在所选周期内的真实市场聚合；只用于行情页列表/热度展示。 */
  final class MarketSectorAggregate {

    private final String sectorId;

    final String name;

    private double deltaSum;

    private double previousSum;

    private boolean hasChange;

    private int advancing;

    private int declining;

    private int unchanged;

    private int pending;

    private int failed;

    private String leaderInstrumentId = "";

    private long leaderChangePpm = Long.MIN_VALUE;

    private MarketSectorAggregate(String sectorId, String name) {
      this.sectorId = sectorId;
      this.name = name;
    }

    private void addMember(String instrumentId, ViewV1 summary) {
      if (summary == null) {
        failed++;
        return;
      }
      switch (summary.status()) {
        case AVAILABLE:
          long changePpm = summary.changePpm();
          if (changePpm > 0L) {
            advancing++;
          } else if (changePpm < 0L) {
            declining++;
          } else {
            unchanged++;
          }
          hasChange = true;
          deltaSum += summary.displayPriceRaw() - summary.referencePriceRaw();
          previousSum += summary.referencePriceRaw();
          if (leaderChangePpm == Long.MIN_VALUE || changePpm > leaderChangePpm) {
            leaderInstrumentId = instrumentId;
            leaderChangePpm = changePpm;
          }
          break;
        case INSUFFICIENT_HISTORY:
          pending++;
          break;
        case HISTORY_UNAVAILABLE:
          failed++;
          break;
        default:
          throw new AssertionError("unreachable market return status");
      }
    }

    boolean hasChange() {
      return hasChange && previousSum > 0d;
    }

    private long averagePpm() {
      return hasChange() ? Math.round(deltaSum / previousSum * 1_000_000d) : 0L;
    }

    private float intensity() {
      return hasChange()
          ? (float) Math.max(0d, Math.min(1d, Math.abs(averagePpm()) / 60_000d))
          : 0f;
    }

    private MarketScreenerContentV1.ToneV1 tone() {
      if (!hasChange()) {
        return MarketScreenerContentV1.ToneV1.MUTED;
      }
      long average = averagePpm();
      return average > 0L
          ? MarketScreenerContentV1.ToneV1.POSITIVE
          : average < 0L
              ? MarketScreenerContentV1.ToneV1.NEGATIVE
              : MarketScreenerContentV1.ToneV1.TEXT;
    }

    String returnText() {
      return hasChange()
          ? signedPercent(averagePpm())
          : label("sxb.ui.market.return.pending", "待历史");
    }

    private String breadthText() {
      StringBuilder text = new StringBuilder();
      text.append(label("sxb.ui.market.advancing", "上涨"))
          .append(" ")
          .append(advancing)
          .append("   ")
          .append(label("sxb.ui.market.declining", "下跌"))
          .append(" ")
          .append(declining)
          .append("   ")
          .append(label("sxb.ui.market.unchanged", "平盘"))
          .append(" ")
          .append(unchanged);
      if (pending > 0) {
        text.append("   ")
            .append(label("sxb.ui.market.pending_history", "待历史"))
            .append(" ")
            .append(pending);
      }
      if (failed > 0) {
        text.append("   ")
            .append(label("sxb.ui.market.history_failed", "读取失败"))
            .append(" ")
            .append(failed);
      }
      return text.toString();
    }

    private String leaderText() {
      if (leaderInstrumentId.isEmpty()) {
        return label("sxb.ui.market.no_leader", "暂无可用代表公司");
      }
      String direction =
          leaderChangePpm >= 0L
              ? label("sxb.ui.market.leader_gain", "领涨")
              : label("sxb.ui.market.leader_loss", "领跌");
      return direction
          + " "
          + instrumentDisplayName(leaderInstrumentId)
          + " "
          + signedPercent(leaderChangePpm);
    }
  }

  /** 按绝对周期收益排列行业块，幅度相同时按显示名称稳定排序。 */
  static final class MarketSectorAggregateComparator
      implements Comparator<MarketSectorAggregate>, Serializable {

    private static final long serialVersionUID = 1L;

    @Override
    public int compare(MarketSectorAggregate left, MarketSectorAggregate right) {
      int byMagnitude = Double.compare(Math.abs(right.averagePpm()), Math.abs(left.averagePpm()));
      return byMagnitude != 0 ? byMagnitude : left.name.compareTo(right.name);
    }
  }

  /** 按绝对涨跌幅度排列行业摘要，幅度相同则按名称稳定排序。 */
  static final class SectorBreadthComparator
      implements Comparator<SectorBreadthAccumulator>, Serializable {

    private static final long serialVersionUID = 1L;

    @Override
    public int compare(SectorBreadthAccumulator left, SectorBreadthAccumulator right) {
      int byMagnitude = Double.compare(Math.abs(right.average()), Math.abs(left.average()));
      return byMagnitude != 0 ? byMagnitude : left.name.compareTo(right.name);
    }
  }

  static final class CommittedOrderContext {

    private final GenerationId generationId;

    private final String instrumentId;

    private final long tick;

    private final Price bid;

    private final Price ask;

    private CommittedOrderContext(
        GenerationId generationId, String instrumentId, long tick, Price bid, Price ask) {
      this.generationId = generationId;
      this.instrumentId = instrumentId;
      this.tick = tick;
      this.bid = bid;
      this.ask = ask;
    }
  }

  /** 左侧自选表的资产类别。 */
  enum AssetFilter {
    WATCHLIST,
    STOCKS,
    FUTURES,
    POSITIONS
  }

  /** 左侧自选表排序方式。 */
  enum MarketSort {
    CHANGE,
    MARKET_CAP
  }

  /** 订单页只显示真实活动委托的非终态筛选。 */
  enum OrderFilter {
    ALL,
    PENDING_TRIGGER,
    ACTIVE,
    PARTIALLY_FILLED,
    PENDING_PROTECTION,
    SUSPENDED;

    private OrderFilter next() {
      switch (this) {
        case ALL:
          return PENDING_TRIGGER;
        case PENDING_TRIGGER:
          return ACTIVE;
        case ACTIVE:
          return PARTIALLY_FILLED;
        case PARTIALLY_FILLED:
          return PENDING_PROTECTION;
        case PENDING_PROTECTION:
          return SUSPENDED;
        case SUSPENDED:
        default:
          return ALL;
      }
    }

    private boolean matches(OrderStatus status) {
      if (this == ALL) {
        return true;
      }
      switch (this) {
        case PENDING_TRIGGER:
          return status == OrderStatus.PENDING_TRIGGER;
        case ACTIVE:
          return status == OrderStatus.ACTIVE;
        case PARTIALLY_FILLED:
          return status == OrderStatus.PARTIALLY_FILLED;
        case PENDING_PROTECTION:
          return status == OrderStatus.PENDING_PROTECTION;
        case SUSPENDED:
          return status == OrderStatus.SUSPENDED;
        case ALL:
        default:
          return true;
      }
    }
  }

  /** 账户活动托盘的显示模式。 */
  enum AccountActivityMode {
    LEDGER,
    FILLS,
    RISK;

    String id() {
      return name().toLowerCase(Locale.ROOT);
    }

    private static AccountActivityMode fromId(String id) {
      for (AccountActivityMode mode : values()) {
        if (mode.id().equalsIgnoreCase(id)) {
          return mode;
        }
      }
      return null;
    }
  }

  /** 原生图表展示模式。 */
  enum ChartMode {
    LINE,
    CANDLE
  }

  /** 原生订单票据方向。 */
  enum TicketSide {
    BUY,
    SELL
  }

  /** 原生买入票据的融资口径。 */
  enum TicketFinancing {
    CASH,
    MARGIN_LONG,
    SHORT_OPEN,
    SHORT_CLOSE
  }

  /** 原生订单票据执行模式。 */
  enum TicketMode {
    MARKET,
    LIMIT,
    STOP;

    private TicketMode next() {
      switch (this) {
        case MARKET:
          return LIMIT;
        case LIMIT:
          return STOP;
        case STOP:
        default:
          return MARKET;
      }
    }
  }

  /** 工作台内键盘数值输入正在编辑的票据字段。 */
  enum NumericInputTarget {
    QUANTITY,
    PRICE,
    EXIT_PLAN_PRICE,
    EXIT_PLAN_PERCENT,
    CREDITS_DEPOSIT,
    CREDITS_WITHDRAW
  }

  /** 退出触发价的输入口径：绝对价格或相对持仓成本的盈亏百分比。 */
  enum ExitPlanTriggerBasis {
    ABSOLUTE_PRICE,
    RETURN_PERCENT;

    private static ExitPlanTriggerBasis parse(String value) {
      for (ExitPlanTriggerBasis basis : values()) {
        if (basis.name().equals(value)) {
          return basis;
        }
      }
      throw new IllegalArgumentException("unknown exit plan trigger basis: " + value);
    }
  }

  /** 仓位退出计划的真实高级订单类型。 */
  enum ExitPlanMode {
    TAKE_PROFIT,
    STOP_LOSS,
    TRAILING_STOP;

    private static ExitPlanMode parse(String value) {
      for (ExitPlanMode mode : values()) {
        if (mode.name().equals(value)) {
          return mode;
        }
      }
      throw new IllegalArgumentException("unknown exit plan mode: " + value);
    }
  }

  Color directionBuy = new Color(TradingWorkstationPaletteV1.POSITIVE, true);

  Color directionSell = new Color(TradingWorkstationPaletteV1.POSITIVE, true);

  Color directionUp = new Color(TradingWorkstationPaletteV1.POSITIVE, true);

  Color directionDown = new Color(TradingWorkstationPaletteV1.POSITIVE, true);

  private UiHooks ui = new UiHooks() {};

  interface UiHooks {

    default void render() {}

    default void renderLocal() {}

    default void rebuildChartRegion() {}

    default void shiftMarketPage(int delta) {}

    default void shiftMarketScreenerPage(int delta) {}

    default boolean refreshCompanyRailContentInPlace() {
      return false;
    }

    default void setCompanyRailSearchText(String text) {}

    default void refreshNumericInputOverlay() {}

    default void clearNumericInputView() {}

    default void clearCompanyRailFocus() {}

    default String currentNumericInputText(String fallback) {
      return fallback;
    }

    default void openNumericInput(NumericInputTarget target) {}

    default void openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType ticketType) {}

    default void openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType ticketType) {}

    default void openCustomCreditsDialog(boolean deposit) {}

    default void openCommodityQuantityEditor() {}

    default void closeWorkstation() {}

    default void refreshChartReadoutLabel() {}
  }

  void attachUiHooks(UiHooks hooks) {
    this.ui = Objects.requireNonNull(hooks, "hooks");
  }

  private UiHooks ui() {
    return ui;
  }

  /** 创建交易终端对话框；依赖、初始快照、只读 provider 和显示设置均在构造时校验。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Campaign-main-thread read bridge; it retains no mutable portfolio state.")
  TradingTerminalSessionController(
      TerminalSnapshotProvider snapshotProvider,
      Optional<GameEconomySnapshot> initialSnapshot,
      TradingSessionProvider runtimeProvider,
      TradingCommandProvider commandProvider,
      PersistenceStatusProvider persistenceStatusProvider,
      CompanyCatalogMigrationUiPort companyCatalogMigrationPort,
      TerminalLocalization localization,
      CreditAmountFormatterPortV1 creditAmountFormatter,
      TerminalDisplaySettingsV1 displaySettings,
      TerminalTradingSettingsV1 tradingSettings,
      ProductQuoteUiProvider productQuoteProvider,
      DividendUiProvider dividendUiProvider,
      DividendPaymentUiCommandPort dividendCommandPort,
      TerminalTestToolHost testTools) {
    this.snapshotProvider = snapshotProvider;
    this.snapshot = initialSnapshot;
    this.runtimeProvider = runtimeProvider;
    this.commandProvider = commandProvider;
    this.persistenceStatusProvider = persistenceStatusProvider;
    this.companyCatalogMigrationPort =
        Objects.requireNonNull(companyCatalogMigrationPort, "companyCatalogMigrationPort");
    this.localization = localization;
    this.companyDisplayNames = CompanyDisplayNameSettings.load();
    this.companyCatalog = CompanyCatalogSettings.load();
    this.companyCatalogEligibility =
        new StarsectorCompanyCatalogInstrumentEligibilityV1(companyCatalog);
    this.creditAmountFormatter =
        Objects.requireNonNull(creditAmountFormatter, "creditAmountFormatter");
    this.displaySettings = Objects.requireNonNull(displaySettings, "displaySettings");
    applyDirectionColorConvention(this.displaySettings, this.localization);
    this.campaignDiagnostics = SectorBourseModPlugin.currentCampaignDiagnostics();
    this.uiRuntimeLog = new TerminalUiRuntimeLog(this.displaySettings, this.campaignDiagnostics);
    this.tradingSettings = Objects.requireNonNull(tradingSettings, "tradingSettings");
    this.stockOnlyProductScope = StockOnlyProductScopeV1.enabled();
    this.ticketMarginLeverage =
        MarginLeverageV1.clampToMaximum(
            MarginLeverageV1.DEFAULT_HALF_UNITS, tradingSettings.maximumMarginLeverageHalfUnits());
    this.productQuoteProvider =
        stockOnlyProductScope ? Optional.empty() : Optional.ofNullable(productQuoteProvider);
    this.dividendUiProvider = Optional.ofNullable(dividendUiProvider);
    this.dividendCommandPort = Optional.ofNullable(dividendCommandPort);
    this.testTools = Objects.requireNonNull(testTools, "testTools");
    this.orderTimeInForce = tradingSettings.defaultTimeInForce();
    this.ticketAutoBatch = true;
    this.orderQuantityDraft = Long.toString(tradingSettings.primaryOrderQuantity());
    this.walletDepositDraft = Long.toString(tradingSettings.walletDepositCredits());
    this.walletWithdrawalDraft = Long.toString(tradingSettings.walletWithdrawalCredits());
    this.navigation =
        NavigationState.initial(
            WorkspaceId.canonicalForNavigation(displaySettings.initialWorkspace()));
  }
}
