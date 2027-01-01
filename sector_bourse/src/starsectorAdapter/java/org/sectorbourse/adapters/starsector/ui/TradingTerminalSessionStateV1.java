/*
 * 职责：持有交易终端会话常量、只读投影缓存、草稿状态、枚举和 UI 刷新钩子。
 * 边界：不访问布局或 GL，不向外部暴露可写业务权威；视图只读取 Rust committed 快照。
 * 线程/生命周期：只由战役主线程上的 TradingTerminalSessionController 持有与释放。
 * 最近修改：2026-12-30。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import java.awt.Color;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;
import org.apache.log4j.Logger;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.trading.OrderTicketQuantityProjectionV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogV1;
import org.sectorbourse.contracts.company.CompanyDisplayNameOverridesV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.company.InstrumentLifecycle;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.equity.EconomyCompanyProjectionV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.MarginLongPreviewV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import org.sectorbourse.ui.AccountActivityModeV1;
import org.sectorbourse.ui.AccountCalendarMetricV1;
import org.sectorbourse.ui.AccountCalendarScopeV1;
import org.sectorbourse.ui.AccountCalendarWindowV1;
import org.sectorbourse.ui.AccountPositionFilterV1;
import org.sectorbourse.ui.CampaignPauseIntentV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.CompanySearchStateV1;
import org.sectorbourse.ui.CreditAmountFormatterPortV1;
import org.sectorbourse.ui.MarketHeatmapWeightProfileV1;
import org.sectorbourse.ui.MarketPerformancePeriodV1;
import org.sectorbourse.ui.NavigationState;
import org.sectorbourse.ui.OrdersViewFilterV1;
import org.sectorbourse.ui.PortholeVisualSettingsV1;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

abstract class TradingTerminalSessionStateV1 {

  static final Logger LOG = Logger.getLogger(TradingTerminalDialogPlugin.class);
  static final int RUNTIME_READ_UNAVAILABLE = 0;
  static final int RUNTIME_READ_FAILED = 1;
  static final int RUNTIME_READ_AVAILABLE = 2;

  static final String WATCHLIST_MEMORY_KEY = "$sector_bourse.ui.watchlist.v1";

  static final String MARKET_PERIOD_MEMORY_KEY = "$sector_bourse.ui.market_period.v1";

  static final StarsectorCashSellableQuantityProjectionV1 CASH_SELLABLE_QUANTITY_PROJECTION =
      StarsectorCashSellableQuantityProjectionV1.INSTANCE;

  static final StarsectorPlayerNumericInputV1 PLAYER_NUMERIC_INPUT =
      StarsectorPlayerNumericInputV1.INSTANCE;

  static final OrderTicketQuantityProjectionV1 ORDER_TICKET_QUANTITY_PROJECTION =
      OrderTicketQuantityProjectionV1.INSTANCE;

  static final long ECONOMY_SNAPSHOT_REFRESH_INTERVAL_NANOS = 2_000_000_000L;

  static final int PRODUCT_QUOTE_HISTORY_DAYS = 365;

  /** 单个无虚拟化绘制页的行预算；完整自选通过翻页访问，不能截断集合本身。 */
  static final int MAX_RENDERED_WATCHLIST_ROWS = 64;

  /** 风险时间线在玩家界面最多显示的事件数；只限制视口，不截断业务事实。 */
  static final int RISK_TIMELINE_MAX_EVENTS = Integer.MAX_VALUE;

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

  /** 账户右侧资金卡片的快捷金额填充；只同步两个内联草稿，不提交钱包命令。 */
  static final String OPTION_ACCOUNT_WALLET_PRESET_PREFIX = "sxb.account.wallet.preset:";

  /** 使用钱包 REPAYMENT 模式偿还当前风险投影的全部未清义务。 */
  static final String OPTION_ACCOUNT_REPAY_DEBT = "sxb.account.repay.debt";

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
  static final String OPTION_EXIT_PLAN_PERCENT_PRESET_PREFIX = "sxb.exit.plan.percent.preset.";

  static final String OPTION_EXIT_PLAN_QUANTITY_EDIT = "sxb.exit.plan.quantity.edit";

  static final String OPTION_EXIT_PLAN_RATIO_PREFIX = "sxb.exit.plan.ratio.";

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

  static final String OPTION_MARKET_HEATMAP_INDUSTRY = "sxb.market.heatmap.industry";

  static final String OPTION_MARKET_HEATMAP_COMPANY = "sxb.market.heatmap.company";

  /** 打开当前热力图权重对应的板块/公司排行浮层。 */
  static final String OPTION_MARKET_RANKING_OPEN = "sxb.market.ranking.open";

  /** 关闭排行浮层；不改变当前热力图范围、行业筛选或所选公司。 */
  static final String OPTION_MARKET_RANKING_CLOSE = "sxb.market.ranking.close";

  /** 打开公司热力图工具栏上的行业筛选浮窗。 */
  static final String OPTION_MARKET_INDUSTRY_FILTER = "sxb.market.industry.filter";

  static final String OPTION_MARKET_PERIOD_CYCLE = "sxb.market.period.cycle";

  static final String OPTION_MARKET_SCREENER_VIEW_PREFIX = "sxb.market.screener.view:";

  static final String OPTION_MARKET_SCREENER_PREVIOUS = "sxb.market.screener.page.previous";

  static final String OPTION_MARKET_SCREENER_NEXT = "sxb.market.screener.page.next";

  static final String OPTION_MARKET_SCREENER_CLEAR_SECTOR = "sxb.market.screener.clear_sector";

  static final String OPTION_MARKET_SCREENER_SECTOR_PREFIX = "sxb.market.screener.sector:";

  static final String OPTION_MARKET_SCREENER_SELECT_PREFIX = "sxb.market.screener.select:";

  static final String OPTION_MARKET_COMPANY_CARD_CLOSE = "sxb.market.company.card.close";

  static final String OPTION_COMPANY_SEARCH_APPLY = "sxb.company.search.apply";

  static final String OPTION_COMPANY_FACTION_CYCLE = "sxb.company.faction.cycle";

  static final String OPTION_COMPANY_INDUSTRY_CYCLE = "sxb.company.industry.cycle";

  static final String OPTION_COMPANY_FACTION_SELECT_PREFIX = "sxb.company.faction.select:";

  static final String OPTION_COMPANY_INDUSTRY_SELECT_PREFIX = "sxb.company.industry.select:";

  static final String OPTION_COMPANY_STATUS_CYCLE = "sxb.company.status.cycle";

  static final String OPTION_COMPANY_CLEAR_FILTERS = "sxb.company.filters.clear";

  static final String OPTION_SELECT_CATALOG_COMPANY_PREFIX = "sxb.select-company-catalog:";

  static final String OPTION_ORDER_FILTER_CYCLE = "sxb.orders.filter.cycle";

  /** 订单快速筛选的稳定前缀；后缀由 OrdersViewFilterV1.id() 提供。 */
  static final String OPTION_ORDER_FILTER_PREFIX = "sxb.orders.filter.";

  static final String OPTION_ORDER_HISTORY_TOGGLE = "sxb.orders.history.toggle";

  /** 在“最近/最早”两种稳定排序之间切换。 */
  static final String OPTION_ORDER_SORT_RECENT = "sxb.orders.sort.recent";

  static final String OPTION_ORDER_SEARCH_APPLY = "sxb.orders.search.apply";

  static final String OPTION_SELECT_ORDER_PREFIX = "sxb.order.select.";

  /** 从选中订单跳到对应公司研究页面；后缀为稳定标的标识。 */
  static final String OPTION_ORDER_VIEW_COMPANY_PREFIX = "sxb.orders.view_company:";

  static final String OPTION_ACCOUNT_ACTIVITY_PREFIX = "sxb.account.activity:";

  static final String OPTION_ACCOUNT_ACTIVITY_PREVIOUS = "sxb.account.activity.page.previous";

  static final String OPTION_ACCOUNT_ACTIVITY_NEXT = "sxb.account.activity.page.next";

  static final String OPTION_ACCOUNT_CALENDAR_PREVIOUS = "sxb.account.calendar.previous";

  static final String OPTION_ACCOUNT_CALENDAR_NEXT = "sxb.account.calendar.next";

  static final String OPTION_ACCOUNT_CALENDAR_DAY_PREFIX = "sxb.account.calendar.day:";

  /** 账户持仓区筛选动作前缀；后缀严格由 AccountPositionFilterV1 解析。 */
  static final String OPTION_ACCOUNT_POSITION_FILTER_PREFIX = "sxb.account.positions.filter:";

  /** 选择持仓行以联动右侧检查器；后缀是真实 instrumentId，不修改仓位或账本。 */
  static final String OPTION_ACCOUNT_POSITION_SELECT_PREFIX = "sxb.account.position.select:";

  /** 打开/关闭账户全屏交易日历；只切换展示层级，不改变账务或日期数据。 */
  static final String OPTION_ACCOUNT_CALENDAR_OPEN = "sxb.account.calendar.open";

  static final String OPTION_ACCOUNT_CALENDAR_CLOSE = "sxb.account.calendar.close";

  /** 月历/年历与金额/百分比切换动作前缀。 */
  static final String OPTION_ACCOUNT_CALENDAR_SCOPE_PREFIX = "sxb.account.calendar.scope:";

  static final String OPTION_ACCOUNT_CALENDAR_METRIC_PREFIX = "sxb.account.calendar.metric:";

  static final String OPTION_COMPANY_NEWS_PREVIOUS = "sxb.company.news.page.previous";

  static final String OPTION_COMPANY_NEWS_NEXT = "sxb.company.news.page.next";

  /** 公司研究页签与新闻详情动作；详情打开参数使用稳定的新闻行 ID，筛选使用分类 ID。 */
  static final String OPTION_COMPANY_RESEARCH_TAB = "company.research.tab";

  static final String OPTION_COMPANY_NEWS_FILTER_PREFIX = "sxb.company.news.filter:";

  static final String OPTION_COMPANY_NEWS_OPEN_PREFIX = "sxb.company.news.open:";

  static final String OPTION_COMPANY_NEWS_CLOSE = "sxb.company.news.close";

  static final String OPTION_MARKET_PREVIOUS_PAGE = "sxb.market.page.previous";

  static final String OPTION_MARKET_NEXT_PAGE = "sxb.market.page.next";

  static final String OPTION_WATCHLIST_TOGGLE = "sxb.watchlist.toggle";

  static final String OPTION_CANCEL_PREFIX = "sxb.cancel:";

  static final String OPTION_SELECT_MARKET_PREFIX = "sxb.select-market:";

  static final String OPTION_WORKSPACE_PREFIX = "sxb.workspace:";

  static final String OPTION_WORKSPACE_BACK = "sxb.workspace.back";

  static final String OPTION_TOGGLE_INSPECTOR = "sxb.inspector.toggle";

  static final String OPTION_EXPORT_DIAGNOSTICS = "sxb.diagnostic.export";

  static final String OPTION_COMPANY_MIGRATION_REVIEW = "sxb.company.migration.review";

  static final String OPTION_COMPANY_MIGRATION_CONFIRM = "sxb.company.migration.confirm";

  static final String OPTION_COMPANY_MIGRATION_REFRESH = "sxb.company.migration.refresh";

  static final String OPTION_COMPANY_MIGRATION_CLOSE = "sxb.company.migration.close";

  static final String OPTION_TEST_PREFIX = "sxb.test:";

  Supplier<Optional<GameEconomySnapshot>> snapshotProvider;

  TradingSessionProvider runtimeProvider;

  TradingCommandProvider commandProvider;

  Supplier<PersistenceStatusSummaryV1> persistenceStatusProvider;

  CompanyCatalogMigrationUiPort companyCatalogMigrationPort;

  TerminalLocalization localization;

  CompanyDisplayNameOverridesV1 companyDisplayNames;

  /** 运行时公司目录；目录缺失时为空索引，不阻断终端。 */
  CompanyCatalogV1 companyCatalog;

  /** 当前终端会话冻结的产品范围开关；随控制器生命周期释放，不跨战役共享。 */
  boolean stockOnlyProductScope;

  CreditAmountFormatterPortV1 creditAmountFormatter;

  TerminalDisplaySettingsV1 displaySettings;

  TerminalUiRuntimeLog uiRuntimeLog;

  StarsectorCampaignDiagnosticsV1 campaignDiagnostics;

  TerminalTradingSettingsV1 tradingSettings;

  TerminalTestToolHost testTools;

  Optional<GameEconomySnapshot> snapshot;

  long lastEconomySnapshotRefreshNanos = System.nanoTime();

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

  Map<String, Long> companyFinancialProjectionMobileIncomeAdjustments = Collections.emptyMap();

  Set<String> companyFinancialProjectionMobileMarketIds = Collections.emptySet();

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

  /** 公司资讯页当前分类筛选；只影响展示，不改变 Rust 新闻流或存档内容。 */
  CompanyResearchContentV1.NewsCategoryV1 companyNewsFilter =
      CompanyResearchContentV1.NewsCategoryV1.ALL;

  /** 当前打开详情的稳定新闻 rowId；关闭 Modal、切换公司或切换页签时清空。 */
  String companyNewsDetailRowId = "";

  /**
   * 观景台和各页嵌入舷窗共享的视觉设置。
   *
   * <p>只影响玻璃染色、反光与流光表现，属于会话内视觉偏好，不写入存档或账务； 重新打开终端时回到默认值，避免玩家在旧存档中继承不可见的界面状态。
   */
  PortholeVisualSettingsV1 portholeVisualSettings = PortholeVisualSettingsV1.defaults();

  /**
   * 行情工作区默认主视图。
   *
   * <p>市场入口首先展示热力图，列表作为玩家主动切换的二级视图；所有会话初始化和关闭重置都必须回到
   * 这里，避免关闭一次终端后下一次打开又悄悄退回列表。玩家在当前会话内切换到列表后不会被快照刷新覆盖。
   */
  MarketScreenerContentV1.ViewV1 marketScreenerMode = MarketScreenerContentV1.ViewV1.HEATMAP;

  /** 热力图聚合口径；只影响当前视图的 tile 投影，不改写筛选或交易状态。 */
  MarketHeatmapScope marketHeatmapScope = MarketHeatmapScope.INDUSTRY;

  /** 排行浮层是否打开；关闭、切出市场页或释放终端引用时必须归零，禁止留下不可见模态。 */
  boolean marketRankingOpen;

  /** 公司热力图选中后显示的非模态浮卡；离开行情页、切换视图或手动关闭时归零。 */
  boolean marketCompanyCardOpen;

  /**
   * 公司浮卡相对主内容区的归一化位置。
   *
   * <p>默认位于热力图右上偏中位置，既靠近选中区域，也不遮住左侧筛选轨；拖动结果只保留在当前 终端会话，不写入存档。
   */
  float marketCompanyCardNormalizedX = 0.68f;

  float marketCompanyCardNormalizedY = 0.06f;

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
  Set<String> watchlistInstrumentIds = new LinkedHashSet<String>();

  AssetFilter assetFilter = AssetFilter.WATCHLIST;

  AssetFilter assetFilterSlideFrom;

  long assetFilterSlideStartNanos = Long.MIN_VALUE;

  MarketSort marketSort = MarketSort.CHANGE;

  /** 是否按势力分区稳定排序；不改变标的集合，也不写入持久化状态。 */
  boolean marketGroupByFaction;

  /** 旧非 retained 行情兜底路径的零基页码；保留给未公开的 FUTURES 分支。 */
  int marketPage;

  /** retained 行情轨道的首个可见行偏移；滚轮只移动该窗口。 */
  int marketScrollRow;

  /** 左侧行情表当前显示的收益周期。 */
  MarketPerformancePeriodV1 marketPerformancePeriod = MarketPerformancePeriodV1.WEEK;

  /** 公司研究左栏的首个可见行偏移；与行情页滚动独立。 */
  int companyListScrollRow;

  /** 公司研究列表的搜索和独立势力/行业筛选；不修改行情页状态。 */
  CompanySearchStateV1 companySearchState = new CompanySearchStateV1();

  String companyFactionFilterId;

  String companyIndustryFilterId;

  InstrumentLifecycle companyStatusFilter;

  /** 订单页只筛选已提交活动委托；终态订单不会伪造为当前可撤委托。 */
  OrderFilter orderFilter = OrderFilter.ALL;

  /** 订单仪表盘的活动/历史快速筛选；与旧兜底 cycle 字段分离，避免终态订单误进活动筛选。 */
  OrdersViewFilterV1 ordersViewFilter = OrdersViewFilterV1.ALL;

  /** true 时订单主表展示只读终态历史；撤单动作仍只接受活动订单。 */
  boolean terminalOrderHistory;

  String selectedOrderId;

  /** 订单搜索和排序只改变可见顺序；遗失焦点后仍保留文本，避免过日刷新清空输入。 */
  String ordersSearchQuery = "";

  boolean ordersSearchFocused;

  boolean ordersSortRecentFirst = true;

  /**
   * 账户活动托盘当前模式。
   *
   * <p>模式顺序、标题和分页策略统一由 {@link AccountActivityModeV1} 描述；该字段只保存当前选择， 不复制页签清单或展示规则。
   */
  AccountActivityModeV1 accountActivityMode = AccountActivityModeV1.LEDGER;

  /** 账户持仓区当前筛选；只改变呈现行集合，不修改已提交仓位。 */
  AccountPositionFilterV1 accountPositionFilter = AccountPositionFilterV1.ALL;

  /** 账户持仓表当前选中行；只影响呈现高亮，不选择交易市场或提交订单。 */
  String selectedAccountPositionRowId = "";

  /** 是否打开独立交易日历页面；与底部活动页签状态互不覆盖。 */
  boolean accountCalendarOpen;

  /** 独立交易日历采用月历还是年历，以及单元格显示金额还是百分比。 */
  AccountCalendarScopeV1 accountCalendarScope = AccountCalendarScopeV1.MONTH;

  AccountCalendarMetricV1 accountCalendarMetric = AccountCalendarMetricV1.AMOUNT;

  /** 账户活动当前零基页码；所有模式共享，但切换模式时回到第一页。 */
  int accountActivityPage;

  /** 日历当前显示的赛季周期；Long.MIN_VALUE 表示尚未对齐到当前游戏日。 */
  long accountCalendarCycle = Long.MIN_VALUE;

  /** 日历当前月份，范围 1..12。 */
  int accountCalendarMonth = 1;

  /** 日历选中的绝对游戏日；Long.MIN_VALUE 表示尚未选择。 */
  long accountCalendarSelectedDay = Long.MIN_VALUE;

  long accountCalendarToday() {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      return -1L;
    }
    try {
      return StarsectorCampaignTime.gameDay(Global.getSector().getClock());
    } catch (RuntimeException | LinkageError failure) {
      return -1L;
    }
  }

  /**
   * 按真实游戏历前后切换日历月份，并把结果写入会话显示状态。
   *
   * <p>窗口边界和未来月份由 {@link AccountCalendarWindowV1} 统一夹紧；切换月份清空选中日， 不改变账本、订单或任何业务投影。
   */
  void shiftAccountCalendarMonth(int delta) {
    long today = accountCalendarToday();
    AccountCalendarWindowV1 window =
        AccountCalendarWindowV1.normalize(
                accountCalendarCycle, accountCalendarMonth, accountCalendarSelectedDay, today)
            .shift(delta, today);
    accountCalendarCycle = window.cycle();
    accountCalendarMonth = window.month();
    accountCalendarSelectedDay = window.selectedDay();
  }

  /**
   * 按真实游戏历前后切换年历周期。
   *
   * <p>周期始终夹紧在 0 与当前游戏年之间；跨年时清除上一年的选中日，防止年历高亮或右侧详情 引用不属于当前年份的日期。该方法只改变展示窗口，不写入账本或业务状态。
   */
  void shiftAccountCalendarYear(int delta) {
    long today = accountCalendarToday();
    AccountCalendarWindowV1 current =
        AccountCalendarWindowV1.normalize(
            accountCalendarCycle, accountCalendarMonth, accountCalendarSelectedDay, today);
    long currentCycle =
        today < 0L ? current.cycle() : today / AccountCalendarWindowV1.DAYS_PER_YEAR;
    long nextCycle = Math.max(0L, Math.min(currentCycle, current.cycle() + (long) delta));
    if (nextCycle == current.cycle()) {
      return;
    }
    accountCalendarCycle = nextCycle;
    accountCalendarMonth = 1;
    if (today >= 0L && today / AccountCalendarWindowV1.DAYS_PER_YEAR == nextCycle) {
      accountCalendarSelectedDay = today;
      accountCalendarMonth =
          (int)
                  ((today % AccountCalendarWindowV1.DAYS_PER_YEAR)
                      / AccountCalendarWindowV1.DAYS_PER_MONTH)
              + 1;
    } else {
      accountCalendarSelectedDay = nextCycle * AccountCalendarWindowV1.DAYS_PER_YEAR;
    }
  }

  /**
   * 把日历窗口恢复到当前游戏日，供“打开交易日历”和日期导航使用。
   *
   * <p>今天不可读时仍经过统一归一化，不会生成负周期或未来日期；该方法只更新 UI 状态。
   */
  void resetAccountCalendarToToday() {
    long today = accountCalendarToday();
    AccountCalendarWindowV1 normalized =
        AccountCalendarWindowV1.normalize(
            Long.MIN_VALUE, 1, AccountCalendarWindowV1.UNINITIALIZED_DAY, today);
    accountCalendarCycle = normalized.cycle();
    accountCalendarMonth = normalized.month();
    accountCalendarSelectedDay = normalized.selectedDay();
  }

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

  Map<String, String> businessTitleCache = new LinkedHashMap<String, String>();

  /** 同一不可变运行时快照、标的和周期复用的周期投影缓存。 */
  CommittedSnapshotV1 chartProjectionSnapshot;

  /** 同一不可变运行时快照和标的复用的按需价格历史源。 */
  CommittedSnapshotV1 chartHistorySnapshot;

  String chartHistoryInstrumentId;

  List<CommittedPriceSampleV1> chartHistoryCache = Collections.emptyList();

  boolean chartHistoryIntraday;

  /** 稳定报价面板的当日区间缓存，按同一 committed snapshot 和标的复用。 */
  CommittedSnapshotV1 directPriceHistorySnapshot;

  String directPriceHistoryInstrumentId;

  List<CommittedPriceSampleV1> directPriceHistoryCache = Collections.emptyList();

  /** ABI148 批量市场/公司视图缓存；只在快照、运行时或 UI 筛选状态变化时重建。 */
  CommittedSnapshotV1 sessionMarketProjectionSnapshot;

  TradingRuntimeSessionV1 sessionMarketProjectionRuntime;

  String sessionMarketProjectionKey;

  TradingRuntimeSessionV1.SessionMarketProjectionV1 sessionMarketProjection;

  /**
   * 热力图面积权重缓存；同一游戏月只登记一次公司市值，月内行情文本和颜色仍随快照刷新。
   *
   * <p>缓存只属于当前运行时会话和 UI 展示层，不写入存档、账本或训练数据；切换运行时由 Presenter 清空，跨月或回档到其他月份由游戏日键自动清空。
   */
  final MarketHeatmapWeightProfileV1 marketHeatmapWeightProfile =
      new MarketHeatmapWeightProfileV1();

  /** ABI149 账户/订单工作台上下文缓存；只在同一不可变快照和运行时上复用 Rust 投影。 */
  CommittedSnapshotV1 sessionWorkstationContextSnapshot;

  TradingRuntimeSessionV1 sessionWorkstationContextRuntime;

  TradingRuntimeSessionV1.SessionWorkstationContextV1 sessionWorkstationContext;

  /** ABI150 会话交易 Presenter 聚合投影缓存；输入或 committed 快照变化时重建。 */
  CommittedSnapshotV1 sessionPresenterProjectionSnapshot;

  TradingRuntimeSessionV1 sessionPresenterProjectionRuntime;

  String sessionPresenterProjectionKey;

  TradingRuntimeSessionV1.SessionPresenterProjectionV1 sessionPresenterProjection;

  String chartProjectionInstrumentId;

  PriceChartPeriodV1 chartProjectionPeriod;

  List<PriceChartProjectedSeriesV1.CandleV1> chartProjectionCache = Collections.emptyList();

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
  ChartWindowMemoV1 chartWindowMemo = new ChartWindowMemoV1();

  ChartPriceRangeMemoV1 chartPriceRangeMemo = new ChartPriceRangeMemoV1();

  ChartAxisTickMemoV1 chartAxisTickMemo = new ChartAxisTickMemoV1();

  ChartTextMemoV1 chartReadoutTextMemo = new ChartTextMemoV1();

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

  /** 当前战役的最近选择是否已从 PersistentData 恢复。 */
  boolean selectionMemoryLoaded;

  /** 首次恢复时暂存公司目录选择，待默认市场完成校验后重新聚焦。 */
  String pendingCatalogSelectionId;

  /** 页面本地导航状态，绝不写入经济存档。 */
  NavigationState navigation;

  // 首次会话输入会把四项更新为活动 UiTheme；默认值仍保持买/涨正向、卖/跌负向，
  // 避免主题激活前的瞬时绘制把两边都显示成上涨色。
  Color directionBuy = initialDirectionColor(true);

  Color directionSell = initialDirectionColor(false);

  Color directionUp = initialDirectionColor(true);

  Color directionDown = initialDirectionColor(false);

  /** 从当前活动主题读取初始方向色，禁止会话状态直接引用固定色板常量。 */
  private static Color initialDirectionColor(boolean positive) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    return new Color(positive ? colors.positive() : colors.negative(), true);
  }

  UiHooks ui = DetachedUiHooks.INSTANCE;

  /** 当前历史源和半开索引窗口只保留一份可见切片。 */
  static final class ChartWindowMemoV1 {
    List<PriceChartProjectedSeriesV1.CandleV1> source;
    int startIndex = -1;
    int endExclusive = -1;
    List<PriceChartProjectedSeriesV1.CandleV1> visible = Collections.emptyList();
    int buildCount;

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
    PriceChartRenderSeriesV1 series;
    PriceChartPriceViewportV1 viewport;
    PriceChartPriceViewportV1.RangeV1 range;
    int buildCount;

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
    List<PriceChartProjectedSeriesV1.CandleV1> source;
    List<PriceChartAxisModelV1.AxisTickV1> ticks = Collections.emptyList();
    boolean resolved;
    int buildCount;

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
    Object source;
    String value;
    int buildCount;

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

  /** 顶部行业宽度只使用显示层的加权涨跌，不进入交易或持久化状态。 */
  static final class SectorBreadthAccumulator {

    final String name;

    final double averageRatio;

    final boolean hasChange;

    SectorBreadthAccumulator(TradingRuntimeSessionV1.SectorBreadthRowV1 value) {
      name = value.name;
      averageRatio = value.averageRatio;
      hasChange = value.hasChange;
    }

    double average() {
      return averageRatio;
    }

    boolean hasChange() {
      return hasChange;
    }
  }

  static MarketScreenerContentV1.ToneV1 screenerTone(String tone) {
    if ("POSITIVE".equals(tone)) {
      return MarketScreenerContentV1.ToneV1.POSITIVE;
    }
    if ("NEGATIVE".equals(tone)) {
      return MarketScreenerContentV1.ToneV1.NEGATIVE;
    }
    if ("TEXT".equals(tone)) {
      return MarketScreenerContentV1.ToneV1.TEXT;
    }
    return MarketScreenerContentV1.ToneV1.MUTED;
  }

  /** 单个行业在所选周期内的真实市场聚合；只用于行情页列表/热度展示。 */
  final class MarketSectorAggregate {

    final String sectorId;

    final String name;

    final boolean hasChange;

    final long averagePpm;

    final float intensity;

    final MarketScreenerContentV1.ToneV1 tone;

    final int advancing;

    final int declining;

    final int unchanged;

    final int pending;

    final int failed;

    final String leaderInstrumentId;

    final long leaderChangePpm;

    MarketSectorAggregate(TradingRuntimeSessionV1.SectorAggregateV1 value) {
      sectorId = value.sectorId;
      name = value.name;
      hasChange = value.hasChange;
      averagePpm = value.averagePpm;
      intensity = value.intensity;
      tone = screenerTone(value.tone);
      advancing = value.advancing;
      declining = value.declining;
      unchanged = value.unchanged;
      pending = value.pending;
      failed = value.failed;
      leaderInstrumentId = value.hasLeader ? value.leaderInstrumentId : "";
      leaderChangePpm = value.leaderChangePpm;
    }

    boolean hasChange() {
      return hasChange;
    }

    long averagePpm() {
      return averagePpm;
    }

    float intensity() {
      return intensity;
    }

    MarketScreenerContentV1.ToneV1 tone() {
      return tone;
    }

    String returnText() {
      return hasChange()
          ? signedPercent(averagePpm())
          : label("sxb.ui.market.return.pending", "待历史");
    }

    String breadthText() {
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

    String leaderText() {
      if (leaderInstrumentId.isEmpty()) {
        return label("sxb.ui.market.no_leader", "暂无可用代表公司");
      }
      String direction =
          leaderChangePpm >= 0L
              ? label("sxb.ui.market.leader_gain", "领涨")
              : label("sxb.ui.market.leader_loss", "领跌");
      return direction + " " + leaderName() + " " + signedPercent(leaderChangePpm);
    }

    String leaderName() {
      return leaderInstrumentId.isEmpty() ? "" : instrumentDisplayName(leaderInstrumentId);
    }

    int leaderColorArgb() {
      return leaderInstrumentId.isEmpty() ? 0 : companyNameColor(leaderInstrumentId);
    }
  }

  static final class CommittedOrderContext {

    final GenerationId generationId;

    final String instrumentId;

    final long tick;

    final Price bid;

    final Price ask;

    CommittedOrderContext(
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

    OrderFilter next() {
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

    boolean matches(OrderStatus status) {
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

    TicketMode next() {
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
    EXIT_PLAN_QUANTITY_PERCENT,
    CREDITS_DEPOSIT,
    CREDITS_WITHDRAW
  }

  /** 退出触发价的输入口径：绝对价格或相对持仓成本的盈亏百分比。 */
  enum ExitPlanTriggerBasis {
    ABSOLUTE_PRICE,
    RETURN_PERCENT;

    static ExitPlanTriggerBasis parse(String value) {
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

    static ExitPlanMode parse(String value) {
      for (ExitPlanMode mode : values()) {
        if (mode.name().equals(value)) {
          return mode;
        }
      }
      throw new IllegalArgumentException("unknown exit plan mode: " + value);
    }
  }

  /** 热力图可按行业聚合或按当前筛选后的公司逐行投影，两种模式共用同一视图。 */
  enum MarketHeatmapScope {
    INDUSTRY,
    COMPANY
  }

  /**
   * 宿主插件尚未调用 {@code attachUiHooks(UiHooks)} 时的隔离回调集合。
   *
   * <p>会话恢复、账本提交和自动化测试可以继续推进，但任何绘制或弹层请求都必须保持无副作用， 不能向内嵌宿主对话框发送尚未初始化的刷新、分页或关闭动作。
   */
  private static final class DetachedUiHooks implements UiHooks {
    private static final DetachedUiHooks INSTANCE = new DetachedUiHooks();

    @Override
    public void render() {
      return;
    }
  }

  interface UiHooks {

    default void render() {}

    default void renderLocal() {}

    default void rebuildChartRegion() {}

    default void shiftMarketPage(int delta) {}

    default void shiftMarketScreenerPage(int delta) {}

    default boolean refreshCompanyRailContentInPlace() {
      return false;
    }

    /** 搜索字符变化时原地刷新订单内容；返回 false 时调用方升级为完整页面重建。 */
    default boolean refreshOrdersContentInPlace() {
      return false;
    }

    default void setCompanyRailSearchText(String text) {}

    /** 在当前公司筛选按钮旁打开滚动选择浮层；具体锚点与层级树由宿主适配器持有。 */
    default void openCompanyFilterPopover(boolean factionFilter) {}

    /** 关闭公司筛选浮层；筛选值提交后再由会话状态触发轨道原地刷新。 */
    default void closeCompanyFilterPopover() {}

    /** 打开公司热力图的行业筛选浮层；锚点与宿主层由当前工作台提供。 */
    default void openMarketIndustryFilterPopover() {}

    /** 关闭公司热力图行业筛选浮层，不改变当前行业条件。 */
    default void closeMarketIndustryFilterPopover() {}

    /** 打开当前热力图权重的板块/公司排行 Modal。 */
    default void openMarketRankingOverlay() {}

    /** 关闭排行 Modal 并释放其 retained 树与宿主引用。 */
    default void closeMarketRankingOverlay() {}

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

    default void closeWorkstation() {}

    default void refreshChartReadoutLabel() {}
  }

  void attachUiHooks(UiHooks hooks) {
    this.ui = Objects.requireNonNull(hooks, "hooks");
  }

  UiHooks ui() {
    return ui;
  }

  static List<PriceChartAxisModelV1.AxisTickV1> chartAxisTicks(
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles) {
    if (visibleCandles == null || visibleCandles.isEmpty()) {
      return Collections.emptyList();
    }
    return PriceChartAxisModelV1.project(
        visibleCandles, 0, visibleCandles.size(), Math.min(3, visibleCandles.size()));
  }

  abstract String signedPercent(long ppm);

  abstract String label(String key, String fallback);

  abstract String instrumentDisplayName(String instrumentId);

  abstract int companyNameColor(String instrumentId);
}
