/*
 * 职责：承载交易终端的 Starsector 对话框、原生面板组合、输入路由和已提交快照渲染。
 * 输入/输出：已提交 economy/runtime 快照、窄交易命令端口和本地化资源输出原生工作台及显式回执。
 * 不变量：命令只引用最近已提交快照；预览无效或刷新失败时禁用写入；内核确认前不乐观改资产。
 * 线程/生命周期：游戏对象、输入、布局和绘制只在战役主线程操作；对话框关闭后不得保留全局 UI 状态。
 * 持久化/ABI：不直接写存档或账本；只通过命令端口和只读 provider 接触运行时与保存状态。
 * 已知限制：原生工作站失败时必须回退文本选项；完整 GL 裁剪、输入法和实机焦点仍需后端门禁验证。
 * 最近修改：2026-12-21。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.Global;
import com.fs.starfarer.api.campaign.BaseCustomUIPanelPlugin;
import com.fs.starfarer.api.campaign.CampaignClockAPI;
import com.fs.starfarer.api.campaign.CustomUIPanelPlugin;
import com.fs.starfarer.api.campaign.CustomVisualDialogDelegate;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.campaign.OptionPanelAPI;
import com.fs.starfarer.api.campaign.TextPanelAPI;
import com.fs.starfarer.api.campaign.rules.MemoryAPI;
import com.fs.starfarer.api.combat.EngagementResultAPI;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.Alignment;
import com.fs.starfarer.api.ui.ButtonAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.CutStyle;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.ui.UIComponentAPI;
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
import java.util.EnumMap;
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
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import org.sectorbourse.adapters.starsector.SectorBourseModPlugin;
import org.sectorbourse.adapters.starsector.StarsectorCampaignStartSettings;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.StarsectorCompanySettings;
import org.sectorbourse.adapters.starsector.StarsectorOrderSettings;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.diagnostics.StarsectorCampaignDiagnosticsV1;
import org.sectorbourse.adapters.starsector.market.StarsectorIndustryDisruptionValuationPortV1;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientException;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.adapters.starsector.observation.GameCommodityObservation;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameIndustryObservation;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.observation.GameRuntimeIdentity;
import org.sectorbourse.adapters.starsector.observation.StarsectorEconomyCompanyProjectionAdapterV1;
import org.sectorbourse.adapters.starsector.persistence.StarsectorFreshSessionBootstrap;
import org.sectorbourse.adapters.starsector.settings.CompanyCatalogSettings;
import org.sectorbourse.adapters.starsector.settings.CompanyDisplayNameSettings;
import org.sectorbourse.adapters.starsector.settings.StockOnlyProductScopeV1;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorMarketReturnPresentationProjectionV1.ViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.EntryTitleCrossfadeV1;
import org.sectorbourse.adapters.starsector.ui.framework.EntryTitleOverlayV1;
import org.sectorbourse.adapters.starsector.ui.framework.GlyphButton;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.NumericInputModalV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartTradeSummaryV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.Table;
import org.sectorbourse.adapters.starsector.ui.framework.TradingFormContentV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingModalScrimV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingNavigationViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingOverlayPanelV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingPanelViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingSliderV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTextFieldV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTicketViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiInputEventV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiLayerKindV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTextAlignment;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.adapters.starsector.ui.framework.WatchlistToggleViewV1;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorBitmapFontV1;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorUiRenderContext;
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
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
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
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.InstrumentAvailability;
import org.sectorbourse.contracts.market.InstrumentStatus;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.market.Quantity;
import org.sectorbourse.contracts.market.RateBps;
import org.sectorbourse.contracts.order.AdvancedOrderSpecV1;
import org.sectorbourse.contracts.order.CashBuyReservationEstimatorV1;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.MarginLongPreviewV1;
import org.sectorbourse.contracts.order.OrderCancelCommandV1;
import org.sectorbourse.contracts.order.OrderCommandStatusV1;
import org.sectorbourse.contracts.order.OrderPreviewV1;
import org.sectorbourse.contracts.order.OrderQuantityRulesV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderReasonCode;
import org.sectorbourse.contracts.order.OrderReservationPolicyV1;
import org.sectorbourse.contracts.order.OrderResultV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderSubmissionCommandV1;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.persistence.GenerationId;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskReasonCodeV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.risk.StockShortPreviewV1;
import org.sectorbourse.contracts.runtime.AccountLedgerEventV1;
import org.sectorbourse.contracts.runtime.AccountUnrealizedPnlReadViewV1;
import org.sectorbourse.contracts.runtime.CampaignStartConfigurationV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyLifecycleTerminalStatusReadViewV1;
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
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionModeV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionResultV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionStatusKindV1;
import org.sectorbourse.contracts.wallet.WalletSagaOutcome;
import org.sectorbourse.ui.CampaignPauseIntentV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.CompanySearchStateV1;
import org.sectorbourse.ui.CreditAmountFormatterPortV1;
import org.sectorbourse.ui.MarketPerformancePeriodV1;
import org.sectorbourse.ui.MarketWatchColumnLayoutV1;
import org.sectorbourse.ui.NavigationState;
import org.sectorbourse.ui.PriceChartAxisModelV1;
import org.sectorbourse.ui.PriceChartBarGeometryV1;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPeriodV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartTechnicalIndicatorsV1;
import org.sectorbourse.ui.PriceChartVerticalBudgetV1;
import org.sectorbourse.ui.PriceChartViewportPresetV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.RuntimeSnapshotDisplayPolicyV1;
import org.sectorbourse.ui.TerminalDisplaySettingsV1;
import org.sectorbourse.ui.TextInputStateV1;
import org.sectorbourse.ui.TradingListWindowV1;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationMetricsV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
import org.sectorbourse.ui.TradingWorkstationSurfaceV1;
import org.sectorbourse.ui.WorkspaceId;
import org.sectorbourse.ui.WorkstationButtonRowLayoutV1;
import org.sectorbourse.ui.WorkstationTextBudgetV1;
import org.sectorbourse.uireadmodel.CompanyCatalogMigrationUiPort;

/**
 * 基于不可变读取和窄 UI 命令端口的交易终端对话框。
 *
 * <p>对话框不直接访问业务内核账本、订单仓库、运行时修改方法或存档文件，只通过 {@link TradingCommandProvider} 预览、提交应用命令，再刷新已提交读取快照。
 *
 * <p>最近一次展示的已提交运行时快照也是命令代际来源。内核确认发布前，对话框不维护第二份乐观投资组合，也不合成成交。
 */
public final class TradingTerminalDialogPlugin
    implements InteractionDialogPlugin, CustomVisualDialogDelegate, CustomUIPanelPlugin {
  private static final Logger LOG = Logger.getLogger(TradingTerminalDialogPlugin.class);

  private static final String WATCHLIST_MEMORY_KEY = "$sector_bourse.ui.watchlist.v1";
  private static final String MARKET_PERIOD_MEMORY_KEY = "$sector_bourse.ui.market_period.v1";
  private static final Color WORKSTATION_HEADER =
      new Color(TradingWorkstationPaletteV1.HEADER, true);
  private static final Color WORKSTATION_NAV = new Color(TradingWorkstationPaletteV1.NAV, true);
  private static final Color WORKSTATION_PANEL = new Color(TradingWorkstationPaletteV1.PANEL, true);
  private static final Color WORKSTATION_PANEL_ALT =
      new Color(TradingWorkstationPaletteV1.PANEL_ALTERNATE, true);
  private static final Color WORKSTATION_CHART = new Color(TradingWorkstationPaletteV1.CHART, true);
  private static final Color WORKSTATION_EDGE = new Color(TradingWorkstationPaletteV1.EDGE, true);
  private static final Color WORKSTATION_GRID = new Color(TradingWorkstationPaletteV1.GRID, true);
  private static final Color WORKSTATION_TEXT = new Color(TradingWorkstationPaletteV1.TEXT, true);
  private static final Color WORKSTATION_MUTED =
      new Color(TradingWorkstationPaletteV1.MUTED_TEXT, true);
  private static final Color WORKSTATION_ACCENT =
      new Color(TradingWorkstationPaletteV1.ACCENT, true);
  private static final Color WORKSTATION_INFO = new Color(TradingWorkstationPaletteV1.INFO, true);
  private static final Color WORKSTATION_WARM = new Color(0xffb45309, true);
  private static volatile Color WORKSTATION_BUY =
      new Color(TradingWorkstationPaletteV1.POSITIVE, true);
  private static volatile Color WORKSTATION_SELL =
      new Color(TradingWorkstationPaletteV1.NEGATIVE, true);
  private static volatile Color WORKSTATION_UP =
      new Color(TradingWorkstationPaletteV1.POSITIVE, true);
  private static volatile Color WORKSTATION_DOWN =
      new Color(TradingWorkstationPaletteV1.NEGATIVE, true);
  private static final Color TRANSPARENT_CONTROL = new Color(0, 0, 0, 0);
  private static final Color WORKSTATION_MA5 = new Color(180, 83, 9);
  private static final Color WORKSTATION_MA10 = new Color(37, 99, 235);
  private static final Color WORKSTATION_MA20 = new Color(124, 58, 237);
  private static final StarsectorStockRiskLiquidationPriceProjectionV1 LIQUIDATION_PRICE_ESTIMATOR =
      StarsectorStockRiskLiquidationPriceProjectionV1.INSTANCE;
  private static final StarsectorCashSellableQuantityProjectionV1
      CASH_SELLABLE_QUANTITY_PROJECTION = StarsectorCashSellableQuantityProjectionV1.INSTANCE;
  private static final StarsectorHoldingPriceDisplayProjectionV1 HOLDING_PRICE_DISPLAY_PROJECTION =
      StarsectorHoldingPriceDisplayProjectionV1.INSTANCE;
  private static final StarsectorPlayerNumericInputV1 PLAYER_NUMERIC_INPUT =
      StarsectorPlayerNumericInputV1.INSTANCE;
  private static final StarsectorMarketPerformancePeriodProjectionV1
      MARKET_PERFORMANCE_PERIOD_PROJECTION = StarsectorMarketPerformancePeriodProjectionV1.INSTANCE;
  private static final StarsectorMarketReturnPresentationProjectionV1
      MARKET_RETURN_PRESENTATION_PROJECTION =
          StarsectorMarketReturnPresentationProjectionV1.INSTANCE;

  private static final boolean STOCK_ONLY_PRODUCT_SCOPE = StockOnlyProductScopeV1.enabled();
  private static final long WORKSTATION_REFRESH_INTERVAL_NANOS = 250_000_000L;
  private static final long ECONOMY_SNAPSHOT_REFRESH_INTERVAL_NANOS = 2_000_000_000L;
  private static final long POINTER_RELEASE_GRACE_NANOS = 500_000_000L;
  private static final int PRODUCT_QUOTE_HISTORY_DAYS = 365;
  private static final int[] CANDLE_BATCH_DIRECTIONS = {1, -1, 0};
  private static final int MAX_RENDERED_WATCHLIST_ROWS = 64;

  /** 风险时间线在玩家界面最多显示的事件数；只限制视口，不截断业务事实。 */
  private static final int RISK_TIMELINE_MAX_EVENTS = 20;

  private static final int POSITION_CLOSE_MIN_PERCENT = 1;
  private static final int POSITION_CLOSE_MAX_PERCENT = 100;
  private static final float MARKET_SPARKLINE_COLUMN_WIDTH = 48f;

  private static final String OPTION_REFRESH = "sxb.refresh";
  private static final String OPTION_CLOSE = "sxb.close";
  private static final String OPTION_BUY_ONE = "sxb.buy.one";
  private static final String OPTION_BUY_TEN = "sxb.buy.ten";
  private static final String OPTION_SELL_ONE = "sxb.sell.one";
  private static final String OPTION_SELL_TEN = "sxb.sell.ten";
  private static final String OPTION_LIMIT_BUY_ONE = "sxb.limit.buy.one";
  private static final String OPTION_LIMIT_SELL_ONE = "sxb.limit.sell.one";
  private static final String OPTION_STOP_SELL_ONE = "sxb.stop.sell.one";
  private static final String OPTION_CUSTOM_MARKET_BUY = "sxb.custom.market.buy";
  private static final String OPTION_CUSTOM_MARKET_SELL = "sxb.custom.market.sell";
  private static final String OPTION_CUSTOM_LIMIT_BUY = "sxb.custom.limit.buy";
  private static final String OPTION_CUSTOM_LIMIT_SELL = "sxb.custom.limit.sell";
  private static final String OPTION_CUSTOM_STOP_SELL = "sxb.custom.stop.sell";
  private static final String OPTION_DEPOSIT_ONE_THOUSAND = "sxb.wallet.deposit.1000";
  private static final String OPTION_WITHDRAW_ONE_THOUSAND = "sxb.wallet.withdraw.1000";
  private static final String OPTION_CUSTOM_DEPOSIT = "sxb.wallet.deposit.custom";
  private static final String OPTION_CUSTOM_WITHDRAW = "sxb.wallet.withdraw.custom";
  private static final String OPTION_INLINE_DEPOSIT = "sxb.wallet.deposit.inline";
  private static final String OPTION_INLINE_WITHDRAW = "sxb.wallet.withdraw.inline";
  private static final String OPTION_TOGGLE_TIME_IN_FORCE = "sxb.order.time_in_force.toggle";
  private static final String OPTION_SELL_ALL_MARKET = "sxb.sell_all.market";
  private static final String OPTION_SELL_ALL_LIMIT = "sxb.sell_all.limit";
  private static final String OPTION_STOP_ALL = "sxb.stop_all";
  private static final String OPTION_SETTLE_TERMINATION = "sxb.termination.settle";
  private static final String OPTION_TICKET_BUY = "sxb.ticket.side.buy";
  private static final String OPTION_TICKET_SELL = "sxb.ticket.side.sell";
  private static final String OPTION_TICKET_MARGIN_TOGGLE = "sxb.ticket.financing.toggle";
  private static final String OPTION_TICKET_SHORT = "sxb.ticket.short";
  private static final String OPTION_TICKET_COVER = "sxb.ticket.cover";
  private static final String OPTION_TICKET_CYCLE_MODE = "sxb.ticket.mode.cycle";
  private static final String OPTION_TICKET_MODE_MARKET = "sxb.ticket.mode.market";
  private static final String OPTION_TICKET_MODE_LIMIT = "sxb.ticket.mode.limit";
  private static final String OPTION_TICKET_MODE_STOP = "sxb.ticket.mode.stop";
  private static final String OPTION_TICKET_TIF_DAY = "sxb.ticket.tif.day";
  private static final String OPTION_TICKET_TIF_GTC = "sxb.ticket.tif.gtc";
  private static final String OPTION_TICKET_AUTO_BATCH = "sxb.ticket.auto_batch";
  private static final String OPTION_TICKET_CANCEL_AUTO_BATCH = "sxb.ticket.auto_batch.cancel";
  private static final String OPTION_TICKET_FILL_QUANTITY = "sxb.ticket.quantity.fill";
  private static final String OPTION_TICKET_QUANTITY_EDIT = "sxb.ticket.quantity.edit";
  private static final String OPTION_TICKET_QUANTITY_MINUS = "sxb.ticket.quantity.minus";
  private static final String OPTION_TICKET_QUANTITY_PLUS = "sxb.ticket.quantity.plus";
  private static final String OPTION_TICKET_PRICE_EDIT = "sxb.ticket.price.edit";
  private static final String OPTION_TICKET_PRICE_LAST = "sxb.ticket.price.last";
  private static final String OPTION_TICKET_PRICE_MINUS = "sxb.ticket.price.minus";
  private static final String OPTION_TICKET_PRICE_PLUS = "sxb.ticket.price.plus";
  private static final String OPTION_TICKET_PREVIEW = "sxb.ticket.preview";
  private static final String OPTION_TOGGLE_CAMPAIGN_PAUSE = "sxb.workstation.pause.toggle";
  private static final String OPTION_POSITION_EXIT_PLAN = "sxb.position.exit_plan";
  private static final String OPTION_EXIT_PLAN_MODE_PREFIX = "sxb.exit.plan.mode.";
  private static final String OPTION_EXIT_PLAN_BASIS_PREFIX = "sxb.exit.plan.basis.";
  private static final String OPTION_EXIT_PLAN_PRICE_EDIT = "sxb.exit.plan.price.edit";
  private static final String OPTION_EXIT_PLAN_PERCENT_EDIT = "sxb.exit.plan.percent.edit";
  private static final String OPTION_EXIT_PLAN_DISTANCE_PREFIX = "sxb.exit.plan.distance.";
  private static final String OPTION_EXIT_PLAN_TIF_DAY = "sxb.exit.plan.tif.day";
  private static final String OPTION_EXIT_PLAN_TIF_GTC = "sxb.exit.plan.tif.gtc";
  private static final String OPTION_EXIT_PLAN_APPLY = "sxb.exit.plan.apply";
  private static final String OPTION_EXIT_PLAN_CANCEL = "sxb.exit.plan.cancel";
  private static final String OPTION_POSITION_CLOSE = "sxb.position.close";
  private static final String OPTION_POSITION_CLOSE_RATIO_PREFIX = "sxb.position.close.ratio.";
  private static final String OPTION_CHART_LINE = "sxb.chart.line";
  private static final String OPTION_CHART_CANDLE = "sxb.chart.candle";
  private static final String OPTION_CHART_RESET = "sxb.chart.reset";
  private static final String OPTION_CHART_FOLLOW = "sxb.chart.follow";
  private static final String OPTION_CHART_PERIOD_CYCLE = "sxb.chart.period.cycle";
  private static final String OPTION_CHART_PERIOD_PREFIX = "sxb.chart.period.";
  private static final String OPTION_CHART_INDICATOR_CYCLE = "sxb.chart.indicator.cycle";
  private static final String OPTION_CHART_VOLUME = "sxb.chart.indicator.volume";
  private static final String OPTION_CHART_MACD = "sxb.chart.indicator.macd";
  private static final String OPTION_CHART_KDJ = "sxb.chart.indicator.kdj";
  private static final String OPTION_CHART_MODE_CYCLE = "sxb.chart.mode.cycle";
  private static final String OPTION_CHART_RANGE_PREFIX = "sxb.chart.range.";
  private static final String OPTION_CHART_RANGE_1M = OPTION_CHART_RANGE_PREFIX + "1m";
  private static final String OPTION_CHART_RANGE_3M = OPTION_CHART_RANGE_PREFIX + "3m";
  private static final String OPTION_CHART_RANGE_1Y = OPTION_CHART_RANGE_PREFIX + "1y";
  private static final String OPTION_CHART_RANGE_ALL = OPTION_CHART_RANGE_PREFIX + "all";
  private static final String OPTION_ASSET_FILTER_PREFIX = "sxb.asset.filter.";
  private static final String OPTION_MARKET_SORT_CHANGE = "sxb.market.sort.change";
  private static final String OPTION_MARKET_SORT_MARKET_CAP = "sxb.market.sort.market_cap";
  private static final String OPTION_MARKET_GROUP_FACTION = "sxb.market.group.faction";
  private static final String OPTION_MARKET_PERIOD_CYCLE = "sxb.market.period.cycle";
  private static final String OPTION_MARKET_SCREENER_VIEW_PREFIX = "sxb.market.screener.view:";
  private static final String OPTION_MARKET_SCREENER_PREVIOUS = "sxb.market.screener.page.previous";
  private static final String OPTION_MARKET_SCREENER_NEXT = "sxb.market.screener.page.next";
  private static final String OPTION_MARKET_SCREENER_CLEAR_SECTOR =
      "sxb.market.screener.clear_sector";
  private static final String OPTION_MARKET_SCREENER_SECTOR_PREFIX = "sxb.market.screener.sector:";
  private static final String OPTION_MARKET_SCREENER_SELECT_PREFIX = "sxb.market.screener.select:";
  private static final String OPTION_COMPANY_SEARCH_APPLY = "sxb.company.search.apply";
  private static final String OPTION_COMPANY_FACTION_CYCLE = "sxb.company.faction.cycle";
  private static final String OPTION_COMPANY_INDUSTRY_CYCLE = "sxb.company.industry.cycle";
  private static final String OPTION_COMPANY_STATUS_CYCLE = "sxb.company.status.cycle";
  private static final String OPTION_COMPANY_CLEAR_FILTERS = "sxb.company.filters.clear";
  private static final String OPTION_SELECT_CATALOG_COMPANY_PREFIX = "sxb.select-company-catalog:";
  private static final String OPTION_ORDER_FILTER_CYCLE = "sxb.orders.filter.cycle";
  private static final String OPTION_ORDER_HISTORY_TOGGLE = "sxb.orders.history.toggle";
  private static final String OPTION_SELECT_ORDER_PREFIX = "sxb.order.select.";
  private static final String OPTION_ACCOUNT_ACTIVITY_PREFIX = "sxb.account.activity:";
  private static final String OPTION_ACCOUNT_ACTIVITY_PREVIOUS =
      "sxb.account.activity.page.previous";
  private static final String OPTION_ACCOUNT_ACTIVITY_NEXT = "sxb.account.activity.page.next";
  private static final String OPTION_COMPANY_NEWS_PREVIOUS = "sxb.company.news.page.previous";
  private static final String OPTION_COMPANY_NEWS_NEXT = "sxb.company.news.page.next";
  private static final String OPTION_MARKET_PREVIOUS_PAGE = "sxb.market.page.previous";
  private static final String OPTION_MARKET_NEXT_PAGE = "sxb.market.page.next";
  private static final String OPTION_WATCHLIST_TOGGLE = "sxb.watchlist.toggle";
  private static final String OPTION_CANCEL_PREFIX = "sxb.cancel:";
  private static final String OPTION_SELECT_MARKET_PREFIX = "sxb.select-market:";
  private static final String OPTION_SELECT_COMMODITY_PREFIX = "sxb.select-commodity:";
  private static final String OPTION_COMMODITY_QUANTITY_EDIT = "sxb.commodity.quantity.edit";
  private static final String OPTION_COMMODITY_PREVIEW_OPEN = "sxb.commodity.preview.open";
  private static final String OPTION_COMMODITY_PREVIEW_CLOSE = "sxb.commodity.preview.close";
  private static final String OPTION_COMMODITY_CONFIRM = "sxb.commodity.confirm";
  private static final String OPTION_COMMODITY_CANCEL_DRAFT = "sxb.commodity.draft.cancel";
  private static final String OPTION_DIVIDEND_PAY_PREFIX = "sxb.dividend.pay:";
  private static final String OPTION_DIVIDEND_CONFIRM = "sxb.dividend.confirm";
  private static final String OPTION_DIVIDEND_CANCEL = "sxb.dividend.cancel";
  private static final String OPTION_WORKSPACE_PREFIX = "sxb.workspace:";
  private static final String OPTION_WORKSPACE_BACK = "sxb.workspace.back";
  private static final String OPTION_TOGGLE_INSPECTOR = "sxb.inspector.toggle";
  private static final String OPTION_EXPORT_DIAGNOSTICS = "sxb.diagnostic.export";
  private static final String OPTION_COMPANY_MIGRATION_REVIEW = "sxb.company.migration.review";
  private static final String OPTION_COMPANY_MIGRATION_CONFIRM = "sxb.company.migration.confirm";
  private static final String OPTION_COMPANY_MIGRATION_REFRESH = "sxb.company.migration.refresh";
  private static final String OPTION_COMPANY_MIGRATION_CLOSE = "sxb.company.migration.close";
  private static final String OPTION_TEST_PREFIX = "sxb.test:";

  private final TerminalSnapshotProvider snapshotProvider;
  private final TradingSessionProvider runtimeProvider;
  private final TradingCommandProvider commandProvider;
  private final PersistenceStatusProvider persistenceStatusProvider;
  private final CompanyCatalogMigrationUiPort companyCatalogMigrationPort;
  private final TerminalLocalization localization;
  private final CompanyDisplayNameOverridesV1 companyDisplayNames;

  /** 运行时公司目录；目录缺失时为空索引，不阻断终端。 */
  private final CompanyCatalogV1 companyCatalog;

  private final StarsectorCompanyCatalogInstrumentEligibilityV1 companyCatalogEligibility;

  private final CreditAmountFormatterPortV1 creditAmountFormatter;
  private final TerminalDisplaySettingsV1 displaySettings;
  private final TerminalUiRuntimeLog uiRuntimeLog;
  private StarsectorCampaignDiagnosticsV1 campaignDiagnostics;
  private final TerminalTradingSettingsV1 tradingSettings;
  private final TerminalTestToolHost testTools;
  private final Optional<ProductQuoteUiProvider> productQuoteProvider;
  private final Optional<DividendUiProvider> dividendUiProvider;
  private final Optional<DividendPaymentUiCommandPort> dividendCommandPort;
  private Optional<GameEconomySnapshot> snapshot;
  private long lastEconomySnapshotRefreshNanos = System.nanoTime();

  /** 最近一次刷新周期读取的商品报价；只由 provider 替换，不按点击重建。 */
  private Optional<ProductQuoteUiProvider.ProductQuoteUiViewV1> productQuoteView = Optional.empty();

  /** 当前选中商品；只在商品筛选页有意义。 */
  private ProductQuoteUiProvider.ProductQuoteKeyV1 selectedCommodityKey;

  /** 请求下一个刷新节拍重新读取商品报价，不在按钮事件内调用 native。 */
  private boolean productQuoteRefreshRequested;

  /** 商品报价读取失败或为空时使用的明确状态；null 表示正常。 */
  private String productQuoteReadError;

  /** 商品名称来源快照，避免每次刷新重复扫描同一经济快照。 */
  private GameEconomySnapshot productNameSnapshot;

  private Map<String, String> productDisplayNames = Collections.emptyMap();

  /** 商品 typed trade 的当前数量草稿；不保存价格或合约正文。 */
  private String commodityQuantityDraft = "1";

  /** 已通过 Rust preview 的商品动作；确认前不提交账本或持仓。 */
  private Optional<LiveRuntimeClientV1.CommodityTradePreviewV1> commodityPreview = Optional.empty();

  /** 当前 preview 是否为 FIFO 平仓。 */
  private boolean commodityPreviewClose;

  /** 正在等待 Rust 回执时禁止重复提交。 */
  private boolean commodityCommandInFlight;

  /** 最近一次商品动作的已提交回执或明确失败。 */
  private String commodityActionMessage;

  private boolean commodityActionMessageError;

  /** 商品 book 只读投影及其读取 fence，避免每个 UI 事件重复访问 native。 */
  private Optional<LiveRuntimeClientV1.CommodityBookViewV1> commodityBook = Optional.empty();

  private String commodityBookIdentity;

  private long commodityBookAuthoritySequence = -1L;

  private String commodityBookReadError;

  private boolean commodityBookRefreshRequested;

  /** 最近一次已提交分红视图的展示投影。 */
  private Optional<DividendUiPresenterV1.ProjectionV1> dividendProjection = Optional.empty();

  /** 请求下一个刷新节拍重新读取分红视图。 */
  private boolean dividendRefreshRequested;

  /** 分红读取为空时的明确状态。 */
  private String dividendReadError;

  /** 已选择但尚未确认的支付 claim；只存在于 UI 内存。 */
  private String pendingDividendClaimId;

  /** 最近一次分红支付动作反馈。 */
  private String dividendActionMessage;

  /** 最近一次分红支付反馈是否为错误。 */
  private boolean dividendActionMessageError;

  // SXB-DESIGN: 命令只从最后一次连贯的已提交运行时快照构造。刷新失败会用空值替换该快照并禁用
  // 交易选项，而不是继续允许基于过期代际、订单版本或市场 tick 写入。
  private Optional<CommittedSnapshotV1> runtimeSnapshot = Optional.empty();

  /**
   * 最近一次成功读取的展示快照。
   *
   * <p>临时读取失败时保留该快照避免整页闪空；所有写入路径仍只使用 {@link #runtimeSnapshot}， 并在顶部明确显示只读过期状态。
   */
  private Optional<CommittedSnapshotV1> displayRuntimeSnapshot = Optional.empty();

  /** 最近一次权威读取失败的稳定短码；只用于过期只读检查器，不参与命令或存档。 */
  private String lastRuntimeFailureCode;

  /** 最近一次轻量运行时修订键；只用于避免无变化时读取完整快照。 */
  private String committedRuntimeRevision;

  /** 与最近已提交读取快照配对的实时运行时。 */
  private Optional<TradingRuntimeSessionV1> renderedRuntime = Optional.empty();

  /** 与最近展示快照配对的运行时；仅用于名称、公司和物料元数据展示。 */
  private Optional<TradingRuntimeSessionV1> displayRuntime = Optional.empty();

  /** 同一快照和所选标的复用的风险账户投影，避免文本回退与面板重复读取借券。 */
  private CommittedSnapshotV1 riskProjectionSnapshot;

  private TradingRuntimeSessionV1 riskProjectionRuntime;

  private String riskProjectionInstrumentId;

  private RiskAccountProjectionReadViewV1 riskProjectionCache;

  /** 同一已提交快照复用的风险与订单事件时间线。 */
  private CommittedSnapshotV1 riskTimelineSnapshot;

  private RiskEventTimelineViewV1 riskTimelineCache;

  /** 同一已提交快照复用的公司展示索引。 */
  private CommittedSnapshotV1 instrumentMetadataSnapshot;

  private TradingRuntimeSessionV1 instrumentMetadataRuntime;

  private Map<String, CompanyLifecycleStateV1> companyByInstrumentId = Collections.emptyMap();

  /** 当前经济快照对应的公司财务来源投影缓存；只随快照或游戏日变化重建。 */
  private String companyFinancialProjectionClassificationHash;

  private long companyFinancialProjectionDay = Long.MIN_VALUE;

  private boolean companyFinancialProjectionCatalogMode;

  private Map<String, EconomyCompanyProjectionV1> companyFinancialProjectionByInstrument =
      Collections.emptyMap();

  /** Rust 公司财务与估值结果只按当前快照/运行时/标的/价格缓存一次。 */
  private CommittedSnapshotV1 companyValuationSnapshot;

  private TradingRuntimeSessionV1 companyValuationRuntime;

  private String companyValuationInstrumentId;

  private Price companyValuationCurrentPrice;

  private Optional<CompanyValuationReadViewV1> companyValuationCache = Optional.empty();

  /** 同一经济快照下的公司期限化停产现金流投影缓存。 */
  private Map<String, IndustryDisruptionProjectionV1> companyDisruptionProjectionByInstrument =
      Collections.emptyMap();

  /** 当前 committed 展示快照对应的完整历史新闻档案缓存。 */
  private CommittedSnapshotV1 companyNewsArchiveSnapshot;

  private TradingRuntimeSessionV1 companyNewsArchiveRuntime;

  private CompanyNewsArchiveSnapshotV1 companyNewsArchive = new CompanyNewsArchiveSnapshotV1();

  /** 自定义可视对话框提供的原生工作站根面板。 */
  private CustomPanelAPI workstationRoot;

  /** 随当前工作站内容重建的子面板。 */
  private CustomPanelAPI workstationContent;

  /** 工作站稳定区域；市场刷新只替换数据区域，不替换导航和命令按钮。 */
  private final Map<WorkstationRegionId, WorkstationRegion> workstationRegions =
      new EnumMap<WorkstationRegionId, WorkstationRegion>(WorkstationRegionId.class);

  /** 固定控件与同根浮层共用的真实 PositionAPI 分层命中路由。 */
  private final UiPositionHitRouterV1 positionHitRouter = new UiPositionHitRouterV1();

  /** 当前构建阶段正在填充的工作站区域。 */
  private WorkstationRegion activeWorkstationRegion;

  /** 市场行按钮只在市场集合或选择变化时重建，价格变化只更新文本。 */
  private final Map<String, ButtonAPI> workstationMarketButtons =
      new LinkedHashMap<String, ButtonAPI>();

  /** 自选加减号的共享 retained 覆盖层；视觉和命中不再分别实现。 */
  private UiRoot marketWatchToggleUiRoot;

  private WatchlistToggleViewV1 marketWatchToggleView;

  private boolean marketWatchToggleLayoutDirty;

  /** 交易/行情页自选与股票轨道的共享 retained 行、控制、迷你图和输入 owner。 */
  private UiRoot marketRailUiRoot;

  private MarketRailViewV1 marketRailView;

  private boolean marketRailLayoutDirty;

  private int marketRailWidth;

  /** 公司研究左栏的共享搜索/筛选/动态行 retained 视图。 */
  private UiRoot companyRailUiRoot;

  private CompanyRailViewV1 companyRailView;

  private boolean companyRailLayoutDirty;

  private int companyRailWidth;

  private List<UiNode> companyRailFocusTargets = Collections.emptyList();

  /** 最近一次主动写入按钮的逻辑文本；ButtonAPI.getText 可能返回引擎处理后的展示文本。 */
  private final Map<String, String> workstationMarketButtonTexts =
      new LinkedHashMap<String, String>();

  /** 行情名称和涨跌是独立像素列，不能用比例字体空格模拟对齐。 */
  private final Map<String, LabelAPI> workstationMarketNameLabels =
      new LinkedHashMap<String, LabelAPI>();

  private final Map<String, LabelAPI> workstationMarketChangeLabels =
      new LinkedHashMap<String, LabelAPI>();

  /** 玩家显式改变筛选、排序或自选集合时，才允许重排并重建市场控件。 */
  private boolean marketRegionRebuildRequested;

  /** 市场表重建时冻结的工具集合；仅结构变化触发重建，tick 价格变化不改变行顺序。 */
  private Set<String> workstationMarketUniverse = Collections.emptySet();

  private Set<String> workstationPositionUniverse = Collections.emptySet();

  /** 当前市场表格元素用于按同一宽度截断更新的行文本。 */
  private TooltipMakerAPI workstationMarketContent;

  /** 关闭自定义可视对话框的回调。 */
  private DialogCallbacks workstationCallbacks;

  /** 引擎提供给背景绘制的面板位置。 */
  private PositionAPI workstationPosition;

  /** 背景纹理失败只记录一次，避免每帧刷日志。 */

  /** 打开时捕获的工作站逻辑宽度。 */
  private float workstationWidth;

  /** 打开时捕获的工作站逻辑高度。 */
  private float workstationHeight;

  /** 当前用于绘制和命中的响应式布局。 */
  private TradingWorkstationLayoutV1 workstationLayout;

  private TradingWorkstationLayoutV1.Bounds workstationInspectorBounds;

  /** 当前区域树对应的导航页面；页面切换才允许重建稳定外壳。 */
  private WorkspaceId workstationWorkspace;

  private WorkspaceId navigationSlideFromWorkspace;
  private long navigationSlideStartNanos = Long.MIN_VALUE;

  /** 当前工作区是否应显示左栏行情监控；页面职责决定，而不是所有页面复用同一骨架。 */
  private boolean workstationShowMarketWatch;

  /** 紧凑视口右侧检查器是否展开；宽屏始终常驻。 */
  private boolean workstationInspectorOpen = true;

  /** 当前布局是否实际包含右侧检查器轨道。 */
  private boolean workstationShowInspector = true;

  /** 当前页 retained 内容测量出的飞船舷窗洞（工作站局部坐标）；仅对同一工作区生效。 */
  private UiRect workstationPortholeBounds = UiRect.EMPTY;

  private WorkspaceId workstationPortholeWorkspace;

  /** 右侧票据/侧栏 retained 内容测量出的舷窗洞（工作站局部坐标）。 */
  private UiRect workstationInspectorPortholeBounds = UiRect.EMPTY;

  private WorkspaceId workstationInspectorPortholeWorkspace;

  /** 左栏 retained 列表测量出的舷窗洞（工作站局部坐标）。 */
  private UiRect workstationRailPortholeBounds = UiRect.EMPTY;

  private WorkspaceId workstationRailPortholeWorkspace;

  /** 当前鼠标所在区域；只有该区域外壳产生轻微上浮。 */
  private WorkstationRegionId hoveredWorkstationRegion;

  /** 顶部 header 内当前 hover 的紧凑段。 */
  private TradingWorkstationHeaderLayoutV1.SlotV1 hoveredHeaderSlot =
      TradingWorkstationHeaderLayoutV1.SlotV1.NONE;

  private TradingWorkstationHeaderLayoutV1 workstationHeaderLayout;
  private TradingWorkstationHeaderViewV1.Navigation workstationHeaderNavigation;
  private UiRoot workstationHeaderUiRoot;
  private TradingWorkstationHeaderViewV1 workstationHeaderView;
  private boolean workstationHeaderLayoutDirty;
  private TradingNavigationViewV1 workstationNavigationView;
  private UiRoot contextHeaderUiRoot;
  private ContextHeaderViewV1 contextHeaderView;
  private boolean contextHeaderLayoutDirty;
  private int contextHeaderWidth;
  private UiRoot companyResearchUiRoot;
  private CompanyResearchViewV1 companyResearchView;
  private CompanyResearchSectionV1 companyResearchSection = CompanyResearchSectionV1.OVERVIEW;
  private CompanyResearchSectionV1 companySectionSlideFrom;
  private long companySectionSlideStartNanos = Long.MIN_VALUE;
  private String companyResearchSelectionKey = "";
  private int companyNewsPage;
  private boolean companyResearchLayoutDirty;
  private float companyResearchWidth;
  private UiRoot marketScreenerUiRoot;
  private MarketScreenerViewV1 marketScreenerView;
  private boolean marketScreenerLayoutDirty;
  private float marketScreenerWidth;
  private MarketScreenerContentV1.ViewV1 marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
  private int marketScreenerPage;
  private String marketSectorFilter;
  private UiRoot priceChartUiRoot;
  private PriceChartViewV1 priceChartView;
  private boolean priceChartLayoutDirty;
  private int priceChartWidth;
  private UiRoot readOnlyDataUiRoot;
  private ReadOnlyDataViewV1 readOnlyDataView;
  private boolean readOnlyDataLayoutDirty;
  private float readOnlyDataWidth;
  private UiRoot staleInspectorUiRoot;
  private ReadOnlyDataViewV1 staleInspectorView;
  private boolean staleInspectorLayoutDirty;
  private float staleInspectorWidth;
  private UiRoot tradingInspectorUiRoot;
  private UiNode tradingInspectorView;
  private TradingTicketViewV1 activeTradingTicketView;
  private boolean tradingInspectorLayoutDirty;
  private float tradingInspectorWidth;

  /** 顶部行业宽度轮播；完整行业集合分页显示，不在布局阶段截成固定四项。 */
  private CommittedSnapshotV1 sectorBreadthTickerSnapshot;

  private List<String> sectorBreadthTickerPages = Collections.emptyList();

  private int sectorBreadthTickerPage;

  private long sectorBreadthTickerRotateNanos;

  /** 入场标题与主工作台共享的单标量交叉过渡。 */
  private EntryTitleCrossfadeV1 entryTitleMotion;

  /** 运行时实际绘制的入场 retained 覆盖节点。 */
  private EntryTitleOverlayV1 entryTitleOverlay;

  private UiRoot entryTitleUiRoot;
  private UiRect entryTitleViewport;
  private boolean entryTitleCompletionLogged;

  /** 原生工作站是否可用；失败时保留文本选项回退。 */
  private boolean nativeWorkstation;

  /** 页签切换只在下一帧重建，避免从旧控件事件回调中拆除当前面板树。 */
  private boolean workstationRebuildPending;

  /** 终端内的显式暂停意图；打开和关闭本身不得改变它。 */
  private CampaignPauseIntentV1 campaignPauseIntent;

  /** 用于在 advance 中检测 ESC 的按下边沿。 */
  private boolean escapeWasDown;

  /** 防止 processInput 与 advance 对同一次关闭重复调用。 */
  private boolean workstationClosing;

  /** 首个 UI 渲染生命周期异常只记录一次，避免每帧刷日志或把异常送回引擎主循环。 */
  private boolean uiRenderFailureLogged;

  /** 当前终端会话性能报告的稳定会话标识。 */
  private String performanceSessionId = "";

  /** 性能报告在关闭时只写一次，报告失败不得阻断关闭。 */
  private boolean performanceReportWritten;

  /** 原生票据当前买卖方向。 */
  private TicketSide ticketSide = TicketSide.BUY;

  /** 原生票据当前执行模式。 */
  private TicketMode ticketMode = TicketMode.MARKET;

  /** 原生买入票据当前使用现金、保证金多头、开空或回补。 */
  private TicketFinancing ticketFinancing = TicketFinancing.CASH;

  /** 当前保证金多头票据选择的逐单杠杆。 */
  private MarginLeverageV1 ticketMarginLeverage = MarginLeverageV1.defaults();

  /** 当前票据上下文对应的最近一次只读保证金预览。 */
  private MarginLongPreviewV1 ticketMarginPreview;

  /** 当前票据是否由仓位卡的平仓动作生成；只改变草稿语义，不代表已提交订单。 */
  private boolean ticketCloseMode;

  /** 仓位卡平仓比例草稿；拖动只更新本地展示，松开后才生成订单草稿。 */
  private int positionClosePercentageDraft = POSITION_CLOSE_MAX_PERCENT;

  /** 保证金预览缓存键；只包含票据输入、已提交市场证据和杠杆。 */
  private String ticketMarginPreviewKey;

  /** “全部”最大可买缓存；与当前输入数量无关，避免无效草稿阻断容量查询。 */
  private long ticketMarginMaximumBuyQuantity = -1L;

  /** “全部”最大可买缓存键；覆盖代际、市场 tick、票据类型、参考价和杠杆。 */
  private String ticketMarginMaximumBuyQuantityKey;

  /** 订单预占策略在终端生命周期内稳定；避免每次绘制重新解析设置。 */
  private OrderReservationPolicyV1 cashReservationPolicy;

  /** 当前已提交价格图表模式。 */
  private ChartMode chartMode = ChartMode.CANDLE;

  /** 当前图表周期。 */
  private PriceChartPeriodV1 chartPeriod = PriceChartPeriodV1.DAY;

  private PriceChartPeriodV1 chartPeriodSlideFrom;
  private long chartPeriodSlideStartNanos = Long.MIN_VALUE;

  /** 当前图表副图指标。 */
  private PriceChartIndicatorV1 chartIndicator = PriceChartIndicatorV1.MACD;

  /** 是否显示与价格来自同一已提交快照的模型市场活动量。 */
  private boolean chartVolumeVisible = true;

  /** 自选列表；资产筛选和排序只改变视图，不修改市场状态。 */
  private final Set<String> watchlistInstrumentIds = new LinkedHashSet<String>();

  private AssetFilter assetFilter = AssetFilter.WATCHLIST;
  private AssetFilter assetFilterSlideFrom;
  private long assetFilterSlideStartNanos = Long.MIN_VALUE;

  private MarketSort marketSort = MarketSort.CHANGE;

  /** 是否按势力分区稳定排序；不改变标的集合，也不写入持久化状态。 */
  private boolean marketGroupByFaction;

  /** 行情监控的零基页码；只在当前筛选和排序结果内移动。 */
  private int marketPage;

  /** 左侧行情表当前显示的收益周期。 */
  private MarketPerformancePeriodV1 marketPerformancePeriod = MarketPerformancePeriodV1.WEEK;

  /** 公司研究列表页码；与行情表页码独立。 */
  private int companyListPage;

  /** 公司研究列表的搜索和独立势力/行业筛选；不修改行情页状态。 */
  private CompanySearchStateV1 companySearchState = new CompanySearchStateV1();

  private String companyFactionFilterId;
  private String companyIndustryFilterId;
  private InstrumentLifecycle companyStatusFilter;

  /** 订单页只筛选已提交活动委托；终态订单不会伪造为当前可撤委托。 */
  private OrderFilter orderFilter = OrderFilter.ALL;

  /** true 时订单主表展示只读终态历史；撤单动作仍只接受活动订单。 */
  private boolean terminalOrderHistory;

  private String selectedOrderId;

  /** 账户活动托盘在 committed 账本流水、成交和派生风险事件之间切换。 */
  private AccountActivityMode accountActivityMode = AccountActivityMode.LEDGER;

  /** 账户活动当前零基页码；所有模式共享，但切换模式时回到第一页。 */
  private int accountActivityPage;

  /** 交易与订单页共用底部活动托盘页签。 */

  /** 当前价格图表的只读可见窗口。 */
  private PriceChartViewportV1 chartViewport = PriceChartViewportV1.initial(0);

  /** 当前图表价格轴的独立缩放视口；只改变本地显示范围。 */
  private PriceChartPriceViewportV1 chartPriceViewport = PriceChartPriceViewportV1.initial();

  /** 最近一次显式选择的纯视口范围预设；手动缩放/平移后清空。 */
  private String chartViewportPreset;

  /** 当前图表可见区域的宿主坐标。 */
  private float lastChartDrawX;

  private float lastChartDrawBottom;

  private float lastChartDrawWidth;

  private float lastChartDrawHeight;

  /** 十字光标是否位于图表内。 */
  private boolean chartCrosshairVisible;

  /** 十字光标的宿主坐标和对应价格。 */
  private float chartCrosshairX;

  private float chartCrosshairY;

  /** 十字光标命中的采样 K 线读数；没有命中时为 -1。 */
  private int chartHoveredCandleIndex = -1;

  private long chartHoverOpenRaw;

  private long chartHoverHighRaw;

  private long chartHoverLowRaw;

  private long chartHoverCloseRaw;

  /** 图表拖动状态。 */
  private boolean chartDragActive;

  /** 上一帧图表拖动指针 X；使用绝对坐标差分，避免窗口失焦后累积 Mouse.getDX()。 */
  private float chartDragLastPointerX;

  private String chartViewInstrumentId;

  /** 自选列表是否已按当前存档初始化，避免玩家清空后再次自动填充。 */
  private boolean watchlistInitialized;

  /** 常驻游标/视口读数标签，避免十字光标移动时重建整个图表区域。 */
  private LabelAPI chartReadoutLabel;

  /** 图表底部三个日期锚点；数据身份变化时原地更新文本。 */
  private List<LabelAPI> chartAxisLabels = Collections.emptyList();

  /** 图表右侧价格锚点；可见窗口或缩放变化时原地更新文本。 */
  private List<LabelAPI> chartPriceAxisLabels = Collections.emptyList();

  /** 标的详情使用的稳定行标签；每 tick 只改文字，不重建 Tooltip 子树。 */
  private QuotePanelState quotePanelState;

  /** 详情标题的行业商品后缀只随经济快照、公司状态和语言变化。 */
  private GameEconomySnapshot businessTitleSnapshot;

  private final Map<String, String> businessTitleCache = new LinkedHashMap<String, String>();

  /** 当前 MA/MACD/KDJ 的技术指标读数，固定在图表下缘显示。 */
  private LabelAPI chartIndicatorLegendLabel;

  /** 同一不可变运行时快照、标的和周期复用的周期投影缓存。 */
  private CommittedSnapshotV1 chartProjectionSnapshot;

  /** 同一不可变运行时快照和标的复用的按需价格历史源。 */
  private CommittedSnapshotV1 chartHistorySnapshot;

  private String chartHistoryInstrumentId;

  private List<CommittedPriceSampleV1> chartHistoryCache = Collections.emptyList();

  /** 稳定报价面板的当日区间缓存，按同一 committed snapshot 和标的复用。 */
  private CommittedSnapshotV1 directPriceHistorySnapshot;

  private String directPriceHistoryInstrumentId;

  private List<CommittedPriceSampleV1> directPriceHistoryCache = Collections.emptyList();

  /** 同一周期、运行时实例和市场日内缓存可见标的参考价，避免重复读取历史。 */
  private MarketPerformancePeriodV1 periodReturnCachePeriod;

  private TradingRuntimeSessionV1 periodReturnCacheRuntime;

  private long periodReturnCacheDay = Long.MIN_VALUE;

  /** 缓存 Rust 已计算完成的周期收益摘要；键只包含已提交标的。 */
  private Map<String, ViewV1> periodReturnSummaries = Collections.emptyMap();

  private final MarketPeriodReferencePricePortV1 periodReturnProjection =
      new StarsectorMarketPeriodReturnProjectionPortV1();

  private String chartProjectionInstrumentId;

  private PriceChartPeriodV1 chartProjectionPeriod;

  private List<PriceChartProjectedSeriesV1.CandleV1> chartProjectionCache = Collections.emptyList();

  /** 商品日线投影只依赖同一不可变报价视图和所选周期。 */
  private ProductQuoteUiProvider.ProductQuoteUiViewV1 commodityChartProjectionView;

  private PriceChartPeriodV1 commodityChartProjectionPeriod;

  private List<PriceChartProjectedSeriesV1.CandleV1> commodityChartProjectionCache =
      Collections.emptyList();

  /** 同一可见蜡烛列表、窗口和副图指标复用的 MA/指标投影。 */
  private List<PriceChartProjectedSeriesV1.CandleV1> chartRenderSource;

  private int chartRenderStartIndex = -1;

  private int chartRenderEndIndex = -1;

  private PriceChartIndicatorV1 chartRenderIndicator;

  private PriceChartRenderSeriesV1 chartRenderSeries;

  /** 同一运行时快照和标的复用的覆盖线投影。 */
  private CommittedSnapshotV1 chartOverlaySnapshot;

  private String chartOverlayInstrumentId;

  private int chartOverlayPointCount = -1;

  private long chartOverlayTick = Long.MIN_VALUE;

  private PriceChartPeriodV1 chartOverlayPeriod;

  private List<PriceChartOverlayProjectionV1.OverlayV1> chartOverlayCache = Collections.emptyList();

  /** 公开事件标记与当前图表 committed 快照和可见窗口绑定。 */
  private CommittedSnapshotV1 chartEventSnapshot;

  private String chartEventInstrumentId;

  private PriceChartPeriodV1 chartEventPeriod;

  private int chartEventStartIndex = -1;

  private int chartEventEndExclusive = -1;

  private List<PriceChartEventMarkerProjectionV1.MarkerV1> chartEventMarkerCache =
      Collections.emptyList();

  /** 重建原生票据时保留的数量草稿。 */
  private String orderQuantityDraft;

  /** 重建原生票据时保留的条件价草稿。 */
  private String orderPriceDraft = "";

  /** 账户钱包自定义存取款的内联输入草稿。 */
  private String walletDepositDraft;

  private String walletWithdrawalDraft;

  /** 键盘数值覆盖层当前编辑的票据字段；为空时覆盖层关闭。 */
  private NumericInputTarget numericInputTarget;

  /** 键盘数值输入当前草稿和可见错误。 */
  private String numericInputDraft = "";

  private String numericInputError;

  /** 覆盖整个工作台的最后添加 Modal 宿主，负责暗幕和输入隔离。 */
  private CustomPanelAPI numericInputModalHost;

  /** 仓位退出计划 Modal；只承载真实高级条件订单，不直接成交。 */
  private CustomPanelAPI exitPlanModalHost;

  private UiRoot exitPlanUiRoot;
  private TradingOverlayPanelV1 exitPlanPanelView;

  private boolean exitPlanModalOpen;

  private ExitPlanMode exitPlanMode = ExitPlanMode.TAKE_PROFIT;

  private ExitPlanTriggerBasis exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;

  private String exitPlanPriceDraft = "";

  private String exitPlanPercentDraft = "10";

  private int exitPlanQuantityPercentage = POSITION_CLOSE_MAX_PERCENT;

  private int exitPlanTrailingDistanceBps = 500;

  private String exitPlanError;

  /** 公司目录人工迁移 Modal；与退出计划共用 retained 覆层和输入所有权。 */
  private CustomPanelAPI companyCatalogMigrationModalHost;

  private UiRoot companyCatalogMigrationUiRoot;
  private boolean companyCatalogMigrationModalOpen;
  private CompanyCatalogMigrationUiPort.PreviewV1 companyCatalogMigrationPreview;
  private CompanyCatalogMigrationUiPort.ResultV1 companyCatalogMigrationResult;

  /** 键盘数值输入覆层使用独立 retained 根，面板与遮罩由层栈统一绘制和路由。 */
  private UiRoot numericInputUiRoot;

  private NumericInputModalV1 numericInputView;

  /** 当前工作区导航下划线的左上坐标。 */
  private float navigationMarkerX;

  /** 当前工作区导航下划线宽度。 */
  private float navigationMarkerWidth;

  /** 最近一次刷新原生数据区域的真实时间；不能使用游戏时间，否则倍速会放大 UI 重建频率。 */
  private long lastWorkstationRefreshNanos = System.nanoTime();

  /** 首次观察到主键抬起但捕获仍在时开始计时，给迟到的 LMB_UP 留出交付宽限。 */
  private long pointerReleaseGraceStartedNanos = Long.MIN_VALUE;

  /** 入场标题动画最近一帧的真实单调时间，避免外部时间倍速加速 UI 过渡。 */
  private long lastEntryTitleAdvanceNanos = Long.MIN_VALUE;

  /** 最近绘制到工作站的战役时钟值。 */
  private long lastWorkstationClockTimestamp = Long.MIN_VALUE;

  /** 最近一次请求市场时钟推进的目标日/日内 tick。 */
  private long lastMarketClockDay = Long.MIN_VALUE;

  private int lastMarketClockTick = -1;

  /** 本次打开是否已记录原生面板创建成功。 */
  private boolean nativeWorkstationReported;

  /** 本次打开是否已记录战役时钟推进。 */
  private boolean workstationClockAdvanceReported;

  /** 中央下区是否显示已提交价格图表。 */
  private boolean workstationChartVisible;

  /** 当前图表对应的品种标识。 */
  private String workstationChartInstrumentId;

  /** 最近记录的图表点数，避免逐帧写日志。 */
  private int lastLoggedChartPointCount = -1;

  /** 最近记录的图表 tick。 */
  private long lastLoggedChartTick = Long.MIN_VALUE;

  /** 最近记录的图表标的。 */
  private String lastLoggedChartInstrumentId;

  /** 最近写入概要日志的快照指纹，避免重复读取对象造成日志刷屏。 */
  private String lastLoggedSnapshotSummary;

  /** 最近驱动数据区域重建的显示指纹；内部历史增长但显示不变时不重建。 */
  private String lastWorkstationDataFingerprint;

  /** 与显示指纹配对的不变运行时快照；引用变化即代表权威数据变化。 */
  private CommittedSnapshotV1 lastWorkstationDataSnapshot;

  private boolean lastWorkstationSnapshotPresent;

  /** 图表在面板内容坐标中的左偏移。 */
  private float workstationChartX;

  /** 图表在面板内容坐标中的上偏移。 */
  private float workstationChartY;

  /** 图表分配宽度。 */
  private float workstationChartWidth;

  /** 图表分配高度。 */
  private float workstationChartHeight;

  /** init 后由游戏持有的对话框句柄。 */
  private InteractionDialogAPI dialog;

  /** 最近命令结果，等待下一次已提交刷新后展示。 */
  private String feedback;

  /** feedback 是否表示拒绝、恢复或不可用状态。 */
  private boolean feedbackError;

  /** 与 {@link System#nanoTime()} 组合生成 UI 命令标识的进程内序号。 */
  private long commandSequence;

  /** 新提交票据使用的有效期策略。 */
  private TimeInForce orderTimeInForce;

  /** 是否把票据拆成每日参与率受限的持久分批订单。 */
  private boolean ticketAutoBatch;

  /** 当前已提交市场选择；首次读取前为空。 */
  private String selectedInstrumentId;

  /** 公司目录候选选择；非空时公司页展示目录事实，但禁止进入交易路径。 */
  private String selectedCatalogCompanyId;

  /** 页面本地导航状态，绝不写入经济存档。 */
  private NavigationState navigation;

  /** 创建交易终端对话框；依赖、初始快照、只读 provider 和显示设置均在构造时校验。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Campaign-main-thread read bridge; it retains no mutable portfolio state.")
  public TradingTerminalDialogPlugin(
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
    this.ticketMarginLeverage =
        MarginLeverageV1.clampToMaximum(
            MarginLeverageV1.DEFAULT_HALF_UNITS, tradingSettings.maximumMarginLeverageHalfUnits());
    this.productQuoteProvider =
        STOCK_ONLY_PRODUCT_SCOPE ? Optional.empty() : Optional.ofNullable(productQuoteProvider);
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

  @Override
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "The game owns the dialog lifecycle; copying this live UI handle would break callbacks.")
  public void init(InteractionDialogAPI interactionDialog) {
    this.uiRuntimeLog.resetSessionBuffer();
    this.dialog = interactionDialog;
    this.numericInputTarget = null;
    this.numericInputModalHost = null;
    this.numericInputUiRoot = null;
    this.numericInputView = null;
    this.numericInputDraft = "";
    this.numericInputError = null;
    this.exitPlanModalHost = null;
    this.exitPlanUiRoot = null;
    this.exitPlanPanelView = null;
    this.exitPlanModalOpen = false;
    this.exitPlanMode = ExitPlanMode.TAKE_PROFIT;
    this.exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;
    this.exitPlanPriceDraft = "";
    this.exitPlanPercentDraft = "10";
    this.exitPlanQuantityPercentage = POSITION_CLOSE_MAX_PERCENT;
    this.exitPlanTrailingDistanceBps = 500;
    this.exitPlanError = null;
    this.companyCatalogMigrationModalHost = null;
    this.companyCatalogMigrationUiRoot = null;
    this.companyCatalogMigrationModalOpen = false;
    this.companyCatalogMigrationPreview = null;
    this.companyCatalogMigrationResult = null;
    this.campaignPauseIntent = null;
    this.performanceSessionId = UUID.randomUUID().toString();
    this.performanceReportWritten = false;
    RuntimePerformanceTelemetryV1.beginSession();
    this.runtimeSnapshot = Optional.empty();
    this.displayRuntimeSnapshot = Optional.empty();
    this.lastRuntimeFailureCode = null;
    this.renderedRuntime = Optional.empty();
    this.displayRuntime = Optional.empty();
    captureCampaignTimeState();
    this.escapeWasDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    this.workstationClosing = false;
    this.uiRenderFailureLogged = false;
    refreshCompanyCatalogMigrationPreview();
    this.entryTitleMotion = null;
    this.entryTitleOverlay = null;
    this.entryTitleUiRoot = null;
    this.entryTitleViewport = null;
    this.entryTitleCompletionLogged = false;
    this.chartViewport = PriceChartViewportV1.initial(0);
    this.chartPriceViewport = PriceChartPriceViewportV1.initial();
    this.chartViewportPreset = null;
    this.chartViewInstrumentId = null;
    this.chartCrosshairVisible = false;
    this.chartHoveredCandleIndex = -1;
    this.chartDragActive = false;
    this.chartDragLastPointerX = 0f;
    this.ticketCloseMode = false;
    this.positionClosePercentageDraft = POSITION_CLOSE_MAX_PERCENT;
    this.watchlistInstrumentIds.clear();
    this.marketRegionRebuildRequested = false;
    this.workstationMarketUniverse = Collections.emptySet();
    this.workstationPositionUniverse = Collections.emptySet();
    this.watchlistInitialized = loadWatchlistPreference();
    this.marketPage = 0;
    if (this.navigation.current() == WorkspaceId.MARKETS) {
      this.assetFilter = AssetFilter.STOCKS;
    }
    this.marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
    this.marketScreenerPage = 0;
    this.marketSectorFilter = null;
    this.clearContextHeaderView();
    this.clearMarketScreenerView();
    this.clearPriceChartView();
    this.companyListPage = 0;
    this.marketGroupByFaction = false;
    this.companySearchState = new CompanySearchStateV1();
    this.companyFactionFilterId = null;
    this.companyIndustryFilterId = null;
    this.companyStatusFilter = null;
    this.clearCompanyRailView();
    this.orderFilter = OrderFilter.ALL;
    this.terminalOrderHistory = false;
    this.selectedOrderId = null;
    this.accountActivityMode = AccountActivityMode.LEDGER;
    this.accountActivityPage = 0;
    this.chartReadoutLabel = null;
    this.quotePanelState = null;
    this.chartAxisLabels = Collections.emptyList();
    this.chartPriceAxisLabels = Collections.emptyList();
    this.chartIndicatorLegendLabel = null;
    this.chartProjectionSnapshot = null;
    this.chartHistorySnapshot = null;
    this.chartHistoryInstrumentId = null;
    this.chartHistoryCache = Collections.emptyList();
    this.directPriceHistorySnapshot = null;
    this.directPriceHistoryInstrumentId = null;
    this.directPriceHistoryCache = Collections.emptyList();
    this.periodReturnCachePeriod = null;
    this.periodReturnCacheRuntime = null;
    this.periodReturnCacheDay = Long.MIN_VALUE;
    this.periodReturnSummaries = Collections.emptyMap();
    this.marketPerformancePeriod = loadMarketPerformancePeriodPreference();
    this.chartProjectionInstrumentId = null;
    this.chartProjectionPeriod = null;
    this.chartProjectionCache = Collections.emptyList();
    this.chartRenderSource = null;
    this.chartRenderStartIndex = -1;
    this.chartRenderEndIndex = -1;
    this.chartRenderIndicator = null;
    this.chartRenderSeries = null;
    this.chartOverlaySnapshot = null;
    this.chartOverlayInstrumentId = null;
    this.chartOverlayPointCount = -1;
    this.chartOverlayTick = Long.MIN_VALUE;
    this.chartOverlayPeriod = null;
    this.chartOverlayCache = Collections.emptyList();
    this.chartEventSnapshot = null;
    this.chartEventInstrumentId = null;
    this.chartEventPeriod = null;
    this.chartEventStartIndex = -1;
    this.chartEventEndExclusive = -1;
    this.chartEventMarkerCache = Collections.emptyList();
    this.riskTimelineSnapshot = null;
    this.riskTimelineCache = null;
    this.selectedCommodityKey = null;
    this.commodityQuantityDraft = "1";
    this.commodityPreview = Optional.empty();
    this.commodityPreviewClose = false;
    this.commodityCommandInFlight = false;
    this.commodityActionMessage = null;
    this.commodityActionMessageError = false;
    this.commodityBook = Optional.empty();
    this.commodityBookIdentity = null;
    this.commodityBookAuthoritySequence = -1L;
    this.commodityBookReadError = null;
    this.commodityBookRefreshRequested = false;
    this.productQuoteView = Optional.empty();
    this.productQuoteRefreshRequested = productQuoteProvider.isPresent();
    this.productQuoteReadError = null;
    this.dividendProjection = Optional.empty();
    this.dividendRefreshRequested = dividendUiProvider.isPresent();
    this.dividendReadError = null;
    this.pendingDividendClaimId = null;
    this.dividendActionMessage = null;
    this.dividendActionMessageError = false;
    this.commodityChartProjectionView = null;
    this.commodityChartProjectionPeriod = null;
    this.commodityChartProjectionCache = Collections.emptyList();
    this.lastWorkstationRefreshNanos = System.nanoTime();
    this.nativeWorkstationReported = false;
    this.workstationRebuildPending = false;
    this.workstationClockAdvanceReported = false;
    this.lastMarketClockDay = Long.MIN_VALUE;
    this.lastMarketClockTick = -1;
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
      dialog.hideTextPanel();
      OptionPanelAPI initialOptions = dialog.getOptionPanel();
      if (initialOptions != null) {
        // 自定义可视层覆盖原生交互壳；清掉底层选项，避免透明舷窗把“你决定”等原版文字选项透出来。
        initialOptions.clearOptions();
      }
      dialog.setBackgroundDimAmount(0f);
      CustomPanelAPI panel = showCenteredWorkstationPanel();
      init(panel, null);
      nativeWorkstation = workstationRoot != null;
      if (!nativeWorkstation) {
        throw new IllegalStateException("custom panel did not initialize its workstation");
      }
      try {
        StarsectorVisualDialogTransparencyV1.configureInteractionDialog(dialog);
        StarsectorVisualDialogTransparencyV1.configureCustomVisual(workstationRoot);
      } catch (RuntimeException | LinkageError failure) {
        // 透明化是视觉增强；回调已经完成时必须保留自定义工作站和输入链。
        logUiWarning("transparency configuration failed; keeping custom workstation", failure);
      }
      logUiSummary(
          "terminalOpen width="
              + workstationWidth
              + " height="
              + workstationHeight
              + " loggingDetailed="
              + displaySettings.uiLoggingDetailed());
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("native workstation creation failed; using text fallback", failure);
      deactivateWorkstationToTextFallback();
    }
    refreshProductQuotes(true);
    refreshDividendView(true);
    render();
  }

  /**
   * 在当前交互对话框的 VisualPanel 上创建居中工作台。
   *
   * <p>`showCustomVisualDialog()` 自带无法通过公开 API 清除的 dim 层，因此主 Shell 不走该入口。
   * 这里先隐藏原生视觉面板、显式设置文本面板尺寸，再重新挂载 CustomPanel，以便区域间隙真正透明。
   */
  private CustomPanelAPI showCenteredWorkstationPanel() {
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
  private void deactivateWorkstationToTextFallback() {
    nativeWorkstation = false;
    workstationRoot = null;
    workstationContent = null;
    workstationLayout = null;
    workstationInspectorBounds = null;
    workstationPosition = null;
    workstationCallbacks = null;
    workstationRegions.clear();
    entryTitleMotion = null;
    entryTitleOverlay = null;
    entryTitleUiRoot = null;
    entryTitleViewport = null;
    entryTitleCompletionLogged = false;
    positionHitRouter.clearAll();
    clearWorkstationNavigationView();
    clearContextHeaderView();
    clearReadOnlyDataView();
    clearStaleInspectorView();
    clearTradingInspectorView();
    workstationMarketContent = null;
    clearMarketScreenerView();
    clearPriceChartView();
    marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
    marketScreenerPage = 0;
    marketSectorFilter = null;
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

  @Override
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "The game owns the custom-panel lifecycle; retaining its handle is required for rebuild.")
  public void init(CustomPanelAPI customPanel, DialogCallbacks dialogCallbacks) {
    workstationRoot = Objects.requireNonNull(customPanel, "customPanel");
    StarsectorVisualDialogTransparencyV1.configureCustomVisual(workstationRoot);
    numericInputTarget = null;
    numericInputModalHost = null;
    numericInputUiRoot = null;
    numericInputView = null;
    numericInputDraft = "";
    numericInputError = null;
    companyCatalogMigrationModalHost = null;
    companyCatalogMigrationUiRoot = null;
    companyCatalogMigrationModalOpen = false;
    companyCatalogMigrationResult = null;
    companyCatalogMigrationPreview = null;
    runtimeSnapshot = Optional.empty();
    displayRuntimeSnapshot = Optional.empty();
    lastRuntimeFailureCode = null;
    renderedRuntime = Optional.empty();
    displayRuntime = Optional.empty();
    workstationCallbacks = dialogCallbacks;
    workstationContent = null;
    workstationWorkspace = null;
    navigationSlideFromWorkspace = null;
    navigationSlideStartNanos = Long.MIN_VALUE;
    assetFilterSlideFrom = null;
    assetFilterSlideStartNanos = Long.MIN_VALUE;
    chartPeriodSlideFrom = null;
    chartPeriodSlideStartNanos = Long.MIN_VALUE;
    companySectionSlideFrom = null;
    companySectionSlideStartNanos = Long.MIN_VALUE;
    workstationShowMarketWatch = false;
    workstationInspectorOpen = true;
    workstationShowInspector = true;
    hoveredWorkstationRegion = null;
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
    companyResearchSection = CompanyResearchSectionV1.OVERVIEW;
    companyResearchSelectionKey = "";
    companyNewsPage = 0;
    companyResearchLayoutDirty = false;
    companyResearchWidth = 0f;
    clearReadOnlyDataView();
    clearStaleInspectorView();
    clearTradingInspectorView();
    clearMarketScreenerView();
    clearPriceChartView();
    nativeWorkstation = true;
    workstationClosing = false;
    uiRenderFailureLogged = false;
    entryTitleMotion = new EntryTitleCrossfadeV1(displaySettings.reduceMotion());
    entryTitleOverlay = new EntryTitleOverlayV1(entryTitleMotion);
    entryTitleUiRoot = new UiRoot(entryTitleOverlay);
    entryTitleViewport = null;
    entryTitleCompletionLogged = !entryTitleMotion.isActive();
    lastEntryTitleAdvanceNanos = System.nanoTime();
    escapeWasDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    if (!productQuoteView.isPresent()) {
      refreshProductQuotes(true);
    }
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
    escapeWasDown = true;
    if (dialog != null) {
      dialog.dismiss();
    }
    releaseWorkstationReferences();
  }

  @Override
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "The engine owns the live panel position; copying it would stale the render coordinates.")
  public void positionChanged(PositionAPI position) {
    workstationPosition = position;
    entryTitleViewport = null;
  }

  @Override
  public void renderBelow(float alphaMult) {
    if (!nativeWorkstation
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

  private void renderBelowFrame(float alphaMult) {
    float alpha = clamp01(alphaMult) * entryMainAlpha();
    long animationTimeNanos = System.nanoTime();
    // 外框、面板间隙与舷窗共享同一层极薄冷色玻璃；不绘制不透明底板，让 Campaign 地图持续可见。
    float windowWidth = workstationPosition.getWidth();
    float windowHeight = workstationPosition.getHeight();
    UiRect chartPorthole = activeWorkstationPorthole();
    UiRect inspectorPorthole = activeWorkstationInspectorPorthole();
    UiRect railPorthole = activeWorkstationRailPorthole();
    float glassTintAlpha =
        clamp01(alpha * TradingWorkstationPortholeV1.glassTintAlpha(animationTimeNanos));
    float glassWhiteAlpha =
        clamp01(
            alpha
                * (TradingWorkstationPortholeV1.glassWhiteAlpha(animationTimeNanos)
                    + TradingWorkstationPortholeV1.glassSheenAlpha(animationTimeNanos)));
    drawRoundedLocalRect(
        new Color(TradingWorkstationPortholeV1.GLASS_TINT_RGB),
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
        clamp01(alpha * 0.34f),
        1f);
    drawHeaderSegments(alpha);
    if (workstationLayout.marketWatch().width() > 0f) {
      TradingWorkstationLayoutV1.Bounds marketWatch = workstationLayout.marketWatch();
      if (railPorthole.isPositive()) {
        drawRoundedLocalWithHoles(
            WORKSTATION_PANEL,
            marketWatch.x(),
            marketWatch.y(),
            marketWatch.width(),
            marketWatch.height(),
            TradingWorkstationChromeV1.PANEL_RADIUS,
            clamp01(TradingWorkstationSurfaceV1.MARKET * alpha),
            Collections.singletonList(railPorthole));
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
      drawRoundedLocalWithHoles(
          WORKSTATION_CHART,
          chart.x(),
          chart.y(),
          chart.width(),
          chart.height(),
          TradingWorkstationChromeV1.PANEL_RADIUS,
          clamp01(TradingWorkstationSurfaceV1.CHART * alpha),
          Collections.singletonList(chartPorthole));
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
        drawRoundedLocalWithHoles(
            WORKSTATION_PANEL_ALT,
            inspector.x(),
            inspector.y(),
            inspector.width(),
            inspector.height(),
            TradingWorkstationChromeV1.PANEL_RADIUS,
            clamp01(TradingWorkstationSurfaceV1.TICKET * alpha),
            Collections.singletonList(inspectorPorthole));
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

  private void drawWorkstationPanelOutline(TradingWorkstationLayoutV1.Bounds bounds, float alpha) {
    if (bounds == null || bounds.width() <= 0f || bounds.height() <= 0f) {
      return;
    }
    drawWorkstationGlassRim(bounds, alpha, TradingWorkstationChromeV1.PANEL_RADIUS, 1f);
  }

  /** 外圈冷色细线、半透明浅蓝玻璃带与内侧白色高光组成统一的面板玻璃包边。 */
  private void drawWorkstationGlassRim(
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
        new Color(TradingWorkstationChromeV1.GLASS_RIM_TINT_RGB, true),
        bounds.x() + tintInset,
        bounds.y() + tintInset,
        Math.max(1f, bounds.width() - tintInset * 2f),
        Math.max(1f, bounds.height() - tintInset * 2f),
        Math.max(1f, safeRadius - tintInset),
        strength * TradingWorkstationChromeV1.GLASS_RIM_TINT_ALPHA,
        TradingWorkstationChromeV1.GLASS_RIM_TINT_WIDTH * scale);
    drawRoundedLocalOutline(
        new Color(TradingWorkstationChromeV1.GLASS_RIM_HIGHLIGHT_RGB, true),
        bounds.x() + highlightInset,
        bounds.y() + highlightInset,
        Math.max(1f, bounds.width() - highlightInset * 2f),
        Math.max(1f, bounds.height() - highlightInset * 2f),
        Math.max(1f, safeRadius - highlightInset),
        strength * TradingWorkstationChromeV1.GLASS_RIM_HIGHLIGHT_ALPHA,
        TradingWorkstationChromeV1.GLASS_RIM_HIGHLIGHT_WIDTH);
  }

  @Override
  public void render(float alphaMult) {
    if (!nativeWorkstation
        || workstationClosing
        || workstationPosition == null
        || workstationLayout == null) {
      return;
    }
    long renderStartNanos = System.nanoTime();
    RuntimePerformanceTelemetryV1.recordFrame(campaignDiagnostics, renderStartNanos);
    try {
      try {
        renderFrame(alphaMult);
      } catch (RuntimeException | LinkageError failure) {
        handleUiRenderFailure("render", failure);
      }
    } finally {
      RuntimePerformanceTelemetryV1.recordRenderDuration(
          campaignDiagnostics, System.nanoTime() - renderStartNanos);
    }
  }

  private void renderFrame(float alphaMult) {
    float x = workstationPosition.getX();
    float y = workstationPosition.getY();
    float height = workstationPosition.getHeight();
    float frameAlpha = clamp01(alphaMult) * entryMainAlpha();
    drawWorkstationHoverAccents(frameAlpha);
    drawLine(
        x + navigationMarkerX,
        y + height - workstationLayout.navigation().bottom() + 1f,
        x + navigationMarkerX + navigationMarkerWidth,
        y + height - workstationLayout.navigation().bottom() + 1f,
        WORKSTATION_ACCENT,
        frameAlpha);
    if (numericInputTarget == null) {
      drawWorkstationChart(frameAlpha);
    }
    renderEntryTitleOverlay(alphaMult);
  }

  private boolean entryTitleMotionActive() {
    return entryTitleMotion != null && entryTitleMotion.isActive();
  }

  private float entryMainAlpha() {
    return entryTitleMotion == null ? 1f : clamp01(entryTitleMotion.mainAlpha());
  }

  private void completeEntryMotion(String reason) {
    if (entryTitleMotion == null) {
      return;
    }
    boolean skipped = entryTitleMotion.complete();
    applyEntryMainOpacity();
    if (skipped) {
      logEntryMotionCompleted(reason);
    }
  }

  private void logEntryMotionCompleted(String reason) {
    if (entryTitleCompletionLogged) {
      return;
    }
    entryTitleCompletionLogged = true;
    logUiSummary("entryCrossfade=complete source=" + reason);
  }

  private void applyEntryMainOpacity() {
    float opacity = entryMainAlpha();
    for (WorkstationRegion region : workstationRegions.values()) {
      for (UIComponentAPI host : region.hosts) {
        applyHostOpacity(host, opacity);
      }
    }
  }

  private static void applyHostOpacity(UIComponentAPI host, float opacity) {
    if (host != null && Math.abs(host.getOpacity() - opacity) > 0.002f) {
      host.setOpacity(opacity);
    }
  }

  private void renderEntryTitleOverlay(float alphaMult) {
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
        new StarsectorUiRenderContext(workstationPosition, clamp01(alphaMult), UiTheme.defaults());
    renderContext.pushClip(viewport);
    try {
      entryTitleUiRoot.paint(renderContext);
    } finally {
      renderContext.popClip();
    }
  }

  private void handleUiRenderFailure(String operation, Throwable failure) {
    if (uiRenderFailureLogged) {
      return;
    }
    uiRenderFailureLogged = true;
    workstationRebuildPending = true;
    completeEntryMotion("render-fallback");
    try {
      logUiWarning("render lifecycle failed operation=" + operation, failure);
    } catch (RuntimeException | LinkageError loggingFailure) {
      return;
    }
  }

  /** 对话框关闭后立即断开引擎面板树引用，阻止隐藏控件继续保留输入、绘制和内存。 */
  private void releaseWorkstationReferences() {
    if (!performanceReportWritten && !performanceSessionId.isEmpty()) {
      performanceReportWritten = true;
      Optional<String> report =
          RuntimePerformanceTelemetryV1.writeReport(campaignDiagnostics, performanceSessionId);
      if (report.isPresent()) {
        logUiSummary("performanceReport=" + report.get());
      }
    }
    nativeWorkstation = false;
    workstationRebuildPending = false;
    campaignPauseIntent = null;
    workstationRoot = null;
    workstationContent = null;
    workstationLayout = null;
    workstationInspectorBounds = null;
    workstationWorkspace = null;
    navigationSlideFromWorkspace = null;
    navigationSlideStartNanos = Long.MIN_VALUE;
    assetFilterSlideFrom = null;
    assetFilterSlideStartNanos = Long.MIN_VALUE;
    chartPeriodSlideFrom = null;
    chartPeriodSlideStartNanos = Long.MIN_VALUE;
    companySectionSlideFrom = null;
    companySectionSlideStartNanos = Long.MIN_VALUE;
    workstationShowMarketWatch = false;
    workstationInspectorOpen = true;
    workstationShowInspector = true;
    hoveredWorkstationRegion = null;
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
    marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
    marketScreenerPage = 0;
    marketSectorFilter = null;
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
    businessTitleSnapshot = null;
    businessTitleCache.clear();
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
    selectedCatalogCompanyId = null;
    companyCatalogMigrationModalHost = null;
    companyCatalogMigrationUiRoot = null;
    companyCatalogMigrationModalOpen = false;
    companyCatalogMigrationResult = null;
    numericInputModalHost = null;
    numericInputTarget = null;
    numericInputDraft = "";
    numericInputError = null;
    ticketAutoBatch = true;
    exitPlanModalHost = null;
    exitPlanUiRoot = null;
    exitPlanPanelView = null;
    exitPlanModalOpen = false;
    exitPlanMode = ExitPlanMode.TAKE_PROFIT;
    exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;
    exitPlanPriceDraft = "";
    exitPlanPercentDraft = "10";
    exitPlanQuantityPercentage = POSITION_CLOSE_MAX_PERCENT;
    exitPlanTrailingDistanceBps = 500;
    exitPlanError = null;
    numericInputUiRoot = null;
    numericInputView = null;
    runtimeSnapshot = Optional.empty();
    displayRuntimeSnapshot = Optional.empty();
    lastRuntimeFailureCode = null;
    renderedRuntime = Optional.empty();
    displayRuntime = Optional.empty();
    committedRuntimeRevision = null;
    riskProjectionSnapshot = null;
    riskProjectionRuntime = null;
    riskProjectionInstrumentId = null;
    riskProjectionCache = null;
    riskTimelineSnapshot = null;
    riskTimelineCache = null;
    instrumentMetadataSnapshot = null;
    instrumentMetadataRuntime = null;
    companyByInstrumentId = Collections.emptyMap();
    companyFinancialProjectionClassificationHash = null;
    companyFinancialProjectionDay = Long.MIN_VALUE;
    companyFinancialProjectionCatalogMode = false;
    companyFinancialProjectionByInstrument = Collections.emptyMap();
    companyDisruptionProjectionByInstrument = Collections.emptyMap();
    clearCompanyValuationCache();
    companyNewsArchiveSnapshot = null;
    companyNewsArchiveRuntime = null;
    companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
    chartProjectionSnapshot = null;
    chartHistorySnapshot = null;
    chartHistoryInstrumentId = null;
    chartHistoryCache = Collections.emptyList();
    directPriceHistorySnapshot = null;
    directPriceHistoryInstrumentId = null;
    directPriceHistoryCache = Collections.emptyList();
    periodReturnCachePeriod = null;
    periodReturnCacheRuntime = null;
    periodReturnCacheDay = Long.MIN_VALUE;
    periodReturnSummaries = Collections.emptyMap();
    chartProjectionInstrumentId = null;
    chartProjectionPeriod = null;
    chartProjectionCache = Collections.emptyList();
    chartRenderSource = null;
    chartRenderStartIndex = -1;
    chartRenderEndIndex = -1;
    chartRenderIndicator = null;
    chartRenderSeries = null;
    chartOverlaySnapshot = null;
    chartOverlayInstrumentId = null;
    chartOverlayPointCount = -1;
    chartOverlayTick = Long.MIN_VALUE;
    chartOverlayPeriod = null;
    chartOverlayCache = Collections.emptyList();
    chartEventSnapshot = null;
    chartEventInstrumentId = null;
    chartEventPeriod = null;
    chartEventStartIndex = -1;
    chartEventEndExclusive = -1;
    chartEventMarkerCache = Collections.emptyList();
    snapshot = Optional.empty();
    activeWorkstationRegion = null;
    marketPage = 0;
    marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
    marketScreenerPage = 0;
    marketSectorFilter = null;
    companyListPage = 0;
    marketGroupByFaction = false;
    companySearchState = new CompanySearchStateV1();
    companyFactionFilterId = null;
    companyIndustryFilterId = null;
    companyStatusFilter = null;
    orderFilter = OrderFilter.ALL;
    terminalOrderHistory = false;
    selectedOrderId = null;
    accountActivityMode = AccountActivityMode.LEDGER;
    accountActivityPage = 0;
    uiRuntimeLog.flush();
    uiRuntimeLog.resetSessionBuffer();
    campaignDiagnostics = null;
  }

  private StarsectorUiRenderContext renderContext(float alphaMult) {
    return new StarsectorUiRenderContext(workstationPosition, alphaMult, UiTheme.defaults());
  }

  private void updateHoveredWorkstationRegion() {
    if (numericInputTarget != null
        || workstationPosition == null
        || workstationLayout == null
        || workstationClosing) {
      hoveredWorkstationRegion = null;
      hoveredHeaderSlot = TradingWorkstationHeaderLayoutV1.SlotV1.NONE;
      if (workstationHeaderView != null
          && workstationHeaderView.setHoveredSlot(hoveredHeaderSlot)) {
        workstationHeaderLayoutDirty = true;
      }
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
      WorkstationRegionId[] priority = {
        WorkstationRegionId.CHART,
        WorkstationRegionId.QUOTE,
        WorkstationRegionId.MARKET,
        WorkstationRegionId.TICKET,
        WorkstationRegionId.HEADER
      };
      for (WorkstationRegionId id : priority) {
        TradingWorkstationLayoutV1.Bounds bounds = workstationRegionBounds(id);
        if (bounds != null
            && bounds.width() > 0f
            && bounds.height() > 0f
            && contains(bounds, localX, localY)) {
          next = id;
          break;
        }
      }
    }
    hoveredWorkstationRegion = next;
    hoveredHeaderSlot =
        next == WorkstationRegionId.HEADER && workstationHeaderLayout != null
            ? workstationHeaderLayout.slotAt(localX, localY)
            : TradingWorkstationHeaderLayoutV1.SlotV1.NONE;
    if (workstationHeaderView != null && workstationHeaderView.setHoveredSlot(hoveredHeaderSlot)) {
      workstationHeaderLayoutDirty = true;
    }
  }

  private boolean workstationInspectorVisible() {
    return workstationShowInspector
        && workstationInspectorBounds != null
        && workstationInspectorOpen;
  }

  private TradingWorkstationLayoutV1.Bounds workstationRegionBounds(WorkstationRegionId id) {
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

  private static boolean contains(
      TradingWorkstationLayoutV1.Bounds bounds, float localX, float localY) {
    return localX >= bounds.x()
        && localX <= bounds.right()
        && localY >= bounds.y()
        && localY <= bounds.bottom();
  }

  /** 当前页面 registered 的舷窗洞；仅当测量来源工作区仍是当前页面时生效。 */
  private UiRect activeWorkstationPorthole() {
    if (workstationLayout == null
        || workstationPortholeWorkspace == null
        || navigation == null
        || navigation.current() != workstationPortholeWorkspace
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
  private void setWorkstationPorthole(WorkspaceId workspace, UiRect localBounds) {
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
  private UiRect activeWorkstationInspectorPorthole() {
    if (workstationLayout == null
        || !workstationShowInspector
        || workstationInspectorBounds == null
        || workstationInspectorPortholeWorkspace == null
        || navigation == null
        || navigation.current() != workstationInspectorPortholeWorkspace
        || !workstationInspectorPortholeBounds.isPositive()) {
      return UiRect.EMPTY;
    }
    return workstationInspectorPortholeBounds;
  }

  /** 记录右侧票据/侧栏 retained 内容测量出的舷窗洞（转换为工作站局部坐标）。 */
  private void setWorkstationInspectorPorthole(WorkspaceId workspace, UiRect localBounds) {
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
  private UiRect activeWorkstationRailPorthole() {
    if (workstationLayout == null
        || workstationRailPortholeWorkspace == null
        || navigation == null
        || navigation.current() != workstationRailPortholeWorkspace
        || !workstationRailPortholeBounds.isPositive()
        || workstationLayout.marketWatch().width() <= 0f) {
      return UiRect.EMPTY;
    }
    return workstationRailPortholeBounds;
  }

  /** 记录左栏 retained 列表测量出的舷窗洞（转换为工作站局部坐标）。 */
  private void setWorkstationRailPorthole(WorkspaceId workspace, UiRect localBounds) {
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
  private void drawLocalRect(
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
  private void drawRoundedLocalRect(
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
  private void drawRoundedLocalOutline(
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
   * 填充圆角矩形但在若干 {@code holes} 处留出真正的未绘制区域：按洞的上下边界切分成水平带， 洞所在带只填左右条带，其余带按外沿圆角规则填充。开口内不写入任何像素，底层
   * Campaign 星图保持可见。
   */
  private void drawRoundedLocalWithHoles(
      Color color,
      float x,
      float y,
      float width,
      float height,
      float radius,
      float alpha,
      List<UiRect> holes) {
    float strength = clamp01(alpha);
    if (width <= 0f || height <= 0f || !(strength > 0f)) {
      return;
    }
    List<UiRect> valid = new ArrayList<UiRect>();
    if (holes != null) {
      for (UiRect hole : holes) {
        if (hole != null
            && hole.isPositive()
            && hole.x() >= x + 1f
            && hole.right() <= x + width - 1f
            && hole.y() >= y + 1f
            && hole.bottom() <= y + height - 1f) {
          valid.add(hole);
        }
      }
    }
    if (valid.isEmpty()) {
      drawRoundedLocalRect(color, x, y, width, height, radius, strength);
      return;
    }
    float effectiveRadius = Math.max(0f, Math.min(radius, Math.min(width, height) * 0.5f));
    List<Float> breakpoints = new ArrayList<Float>();
    breakpoints.add(Float.valueOf(y));
    breakpoints.add(Float.valueOf(y + height));
    for (UiRect hole : valid) {
      breakpoints.add(Float.valueOf(hole.y()));
      breakpoints.add(Float.valueOf(hole.bottom()));
    }
    Collections.sort(breakpoints);
    for (int index = 0; index + 1 < breakpoints.size(); index++) {
      float bandTop = breakpoints.get(index).floatValue();
      float bandBottom = breakpoints.get(index + 1).floatValue();
      float bandHeight = bandBottom - bandTop;
      if (!(bandHeight > 0.01f)) {
        continue;
      }
      List<UiRect> active = new ArrayList<UiRect>();
      for (UiRect hole : valid) {
        if (hole.y() <= bandTop + 0.01f && hole.bottom() >= bandBottom - 0.01f) {
          active.add(hole);
        }
      }
      if (active.isEmpty()) {
        if (Math.abs(bandTop - y) < 0.01f) {
          drawRoundedLocalRect(color, x, bandTop, width, bandHeight, effectiveRadius, strength);
          if (bandHeight > effectiveRadius) {
            float squareHeight = Math.min(effectiveRadius, bandHeight);
            drawLocalRect(color, x, bandBottom - squareHeight, width, squareHeight, strength);
          }
        } else if (Math.abs(bandBottom - (y + height)) < 0.01f) {
          drawRoundedLocalRect(color, x, bandTop, width, bandHeight, effectiveRadius, strength);
          if (bandHeight > effectiveRadius) {
            float squareHeight = Math.min(effectiveRadius, bandHeight);
            drawLocalRect(color, x, bandTop, width, squareHeight, strength);
          }
        } else {
          drawLocalRect(color, x, bandTop, width, bandHeight, strength);
        }
      } else {
        active.sort((left, right) -> Float.compare(left.x(), right.x()));
        float cursor = x;
        for (UiRect hole : active) {
          if (hole.x() > cursor) {
            drawLocalRect(color, cursor, bandTop, hole.x() - cursor, bandHeight, strength);
          }
          cursor = Math.max(cursor, hole.right());
        }
        if (cursor < x + width) {
          drawLocalRect(color, cursor, bandTop, x + width - cursor, bandHeight, strength);
        }
      }
    }
    fillRoundedHoleCornerPockets(color, valid, strength);
  }

  /**
   * 把方形挖洞的四角补回成与舷窗开口同半径的圆角外沿。
   *
   * <p>金属边带覆盖开口半径以外的圆角环；若只挖方孔，方角会从圆环外露出一块透明地图。 这里以方孔角点 为扇心，沿同心圆弧逐段三角扇填充，内缘精确贴合开口弧，不再向开口内溢出。
   */
  private void fillRoundedHoleCornerPockets(Color color, List<UiRect> holes, float strength) {
    if (holes == null || holes.isEmpty() || !(strength > 0f)) {
      return;
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    setFillColor(color, clamp01(strength));
    try {
      for (UiRect hole : holes) {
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
      }
    } finally {
      GL11.glPopAttrib();
    }
  }

  private void emitRoundedHoleCornerFan(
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

  private void emitLocalVertex(float localX, float localY) {
    GL11.glVertex2f(
        workstationPosition.getX() + localX,
        workstationPosition.getY() + workstationPosition.getHeight() - localY);
  }

  /** 飞船舷窗：共享外框玻璃已在底层呼吸，这里只画金属边带、密封圈、内缘流光与四角铆钉。 */
  private void drawWorkstationPortholeFrame(UiRect hole, float alpha, long animationTimeNanos) {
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
        new Color(0xffdff8fc),
        hole.x() + glassInset,
        hole.y() + glassInset,
        Math.max(1f, hole.width() - glassInset * 2f),
        Math.max(1f, hole.height() - glassInset * 2f),
        Math.max(1f, radius - glassInset),
        strength * rimAlpha,
        1.3f);
    // 用逐像素外扩的同心圆角描边组成弧形金属框带，圆角与开口同曲率，不覆盖开口内部。
    Color[] bandColors = {
      new Color(0xffd7dde5), new Color(0xffcdd4dc), new Color(0xffbcc5cf), new Color(0xffaeb7c2)
    };
    int steps = Math.max(1, Math.round(band));
    float stepWidth = band / steps;
    for (int step = 0; step < steps; step++) {
      float offset = (step + 0.5f) * stepWidth;
      drawRoundedLocalOutline(
          bandColors[Math.min(step, bandColors.length - 1)],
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
        new Color(0xff6b7280),
        hole.x() - outer,
        hole.y() - outer,
        hole.width() + outer * 2f,
        hole.height() + outer * 2f,
        radius + outer,
        strength * 0.84f,
        1f);
    drawRoundedLocalOutline(
        new Color(0xff3f4a57),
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
    float[][] centers = {
      {hole.x() + radius - diag, hole.y() + radius - diag},
      {hole.right() - radius + diag, hole.y() + radius - diag},
      {hole.x() + radius - diag, hole.bottom() - radius + diag},
      {hole.right() - radius + diag, hole.bottom() - radius + diag}
    };
    for (float[] center : centers) {
      drawRoundedLocalRect(
          new Color(0xff7b8794), center[0] - 2.2f, center[1] - 2.2f, 4.4f, 4.4f, 2.2f, strength);
      drawRoundedLocalRect(
          new Color(0xffe8ecf1), center[0] - 1.4f, center[1] - 1.4f, 2.8f, 2.8f, 1.4f, strength);
    }
  }

  /** 用圆角玻璃底板填充数据面板，并在顶部到底部之间做轻微明度渐变。 */
  private void drawRoundedBounds(
      Color color, TradingWorkstationLayoutV1.Bounds bounds, float alpha, float radius) {
    drawRoundedBounds(color, bounds, alpha, radius, true);
  }

  /** 顶部四个组件共享圆角玻璃几何，但各自底板、hover 和轮廓独立。 */
  private void drawHeaderSegments(float alpha) {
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

  private void drawHeaderSegment(
      TradingWorkstationLayoutV1.Bounds bounds, Color fill, float alpha) {
    drawRoundedHeaderFill(fill, bounds, clamp01(alpha));
    drawWorkstationGlassRim(bounds, alpha, TradingWorkstationChromeV1.HEADER_RADIUS, 0.82f);
  }

  /** 四段命令栏各自绘制独立圆角玻璃底板，段间缝隙保持透明。 */
  private void drawRoundedHeaderFill(
      Color color, TradingWorkstationLayoutV1.Bounds bounds, float alpha) {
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
  private void drawRoundedSolidBounds(
      Color color, TradingWorkstationLayoutV1.Bounds bounds, float alpha, float radius) {
    drawRoundedBounds(color, bounds, alpha, radius, false);
  }

  private void drawRoundedBounds(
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
  private static void drawRoundedScreenShape(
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

  private static void emitRoundedArc(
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

  private static void emitRoundedVertex(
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

  private static float runtimeLineWidth(float logicalWidth) {
    float scale = 1f;
    try {
      scale = Math.max(1f, Global.getSettings().getScreenScaleMult());
    } catch (RuntimeException | LinkageError ignored) {
      scale = 1f;
    }
    return Math.max(1f, logicalWidth * scale);
  }

  private static void setPanelVertex(
      float x, float y, float top, float bottom, Color color, float topAlpha, float bottomAlpha) {
    float ratio = clamp01((top - y) / Math.max(1f, top - bottom));
    setFillColor(color, topAlpha + (bottomAlpha - topAlpha) * ratio);
    GL11.glVertex2f(x, y);
  }

  /** 仅在当前 hover 区域绘制共享强调段，不保留常驻装饰、ASCII 或旧轮廓层。 */
  private void drawWorkstationHoverAccents(float alphaMult) {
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
    float hostX = workstationPosition.getX();
    float hostTop = workstationPosition.getY() + workstationPosition.getHeight();
    drawHoveredPanelAccents(hostX, hostTop, hoverBounds, clamp01(alphaMult));
  }

  /** 悬浮区域使用共享的圆角强调段，不把相邻面板连成一整块。 */
  private void drawHoveredPanelAccents(
      float hostX, float hostTop, TradingWorkstationLayoutV1.Bounds bounds, float alpha) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glLineWidth(runtimeLineWidth(1.25f));
    GL11.glBegin(GL11.GL_LINES);
    for (TradingWorkstationChromeV1.SegmentV1 segment :
        TradingWorkstationChromeV1.hoverAccentSegments(bounds)) {
      setLineColor(chromeToneColor(segment.tone()), clamp01(alpha * segment.alpha()));
      GL11.glVertex2f(hostX + segment.x1(), hostTop - segment.y1());
      GL11.glVertex2f(hostX + segment.x2(), hostTop - segment.y2());
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  private static Color chromeToneColor(TradingWorkstationChromeV1.Tone tone) {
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

  private static void setLineColor(Color color, float alphaMult) {
    setFillColor(color, alphaMult);
  }

  private static void setFillColor(Color color, float alphaMult) {
    GL11.glColor4f(
        color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, clamp01(alphaMult));
  }

  private static float clamp01(float value) {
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
          || companyCatalogMigrationModalOpen
          || numericInputTarget != null
          || exitPlanModalOpen) {
        ModalInputCaptureV1.captureResidual(events);
      }
    }
  }

  private boolean modalOverlayOpen() {
    return companyCatalogMigrationModalOpen || numericInputTarget != null || exitPlanModalOpen;
  }

  private void processInputEvents(List<InputEventAPI> events) {
    // 空格只切换战役时钟，不改变运行时快照、订单代际或市场 tick；输入框获得事件时优先由其自行消费。
    boolean modalInputActiveAtStart = modalOverlayOpen();
    for (InputEventAPI event : events) {
      if (companyCatalogMigrationModalOpen) {
        if (dispatchRetainedOverlayEvent(
            companyCatalogMigrationUiRoot,
            companyCatalogMigrationModalHost,
            event,
            this::closeCompanyCatalogMigrationModal)) {
          event.consume();
        }
        continue;
      }
      if (numericInputTarget != null) {
        if (dispatchRetainedOverlayEvent(
            numericInputUiRoot, numericInputModalHost, event, this::cancelNumericInput)) {
          event.consume();
        }
        continue;
      }
      if (exitPlanModalOpen) {
        if (dispatchRetainedOverlayEvent(
            exitPlanUiRoot, exitPlanModalHost, event, this::closeExitPlanModal)) {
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
                : StarsectorUiInputMapperV1.pointerDown(event, marketPosition);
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
        escapeWasDown = true;
        closeWorkstation();
        event.consume();
        return;
      }
      if (event.getEventValue() == Keyboard.KEY_SPACE) {
        toggleCampaignPause();
        event.consume();
        continue;
      }
    }
  }

  private boolean dispatchFocusedRetainedTextFieldKey(InputEventAPI event) {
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

  private static boolean dispatchFocusedTextFieldKey(UiRoot root, UiInputEventV1 event) {
    if (root == null || !(root.keyboardFocus() instanceof TradingTextFieldV1)) {
      return false;
    }
    return root.dispatchInput(event);
  }

  /** 把游戏输入交给共享浮层根；层栈负责焦点、阻断、关闭和焦点恢复。 */
  private boolean dispatchRetainedOverlayEvent(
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
      normalized = StarsectorUiInputMapperV1.pointerDown(event, host);
    } else if (event.isLMBUpEvent()) {
      normalized = StarsectorUiInputMapperV1.pointerUp(event, host);
    } else if (event.isMouseMoveEvent()) {
      normalized = StarsectorUiInputMapperV1.pointerMove(event, host);
    } else if (event.isMouseScrollEvent()) {
      normalized = StarsectorUiInputMapperV1.wheel(event, host);
    } else if (event.isKeyDownEvent() || event.isKeyUpEvent() || event.isRepeat()) {
      normalized = StarsectorUiInputMapperV1.key(event);
    }
    if (normalized == null) {
      return false;
    }
    boolean handled = root.dispatchInput(normalized);
    if (!root.topLayer().isPresent()) {
      onClosed.run();
      return true;
    }
    return handled;
  }

  private void companyRailSearchChanged(String value) {
    companySearchState.setQuery(value == null ? "" : value);
    companyListPage = 0;
    refreshCompanyRailContentInPlace();
  }

  private void companyRailSearchSubmitted(String value) {
    companyRailSearchChanged(value);
  }

  private void companyRailSearchCancelled() {
    if (companyRailUiRoot != null) {
      companyRailUiRoot.requestFocus(null);
    }
  }

  private void applyCompanyRailSearch() {
    companyListPage = 0;
    refreshCompanyRailContentInPlace();
  }

  /** 固定控件只扫描当前输入层，动作仍回主终端的统一 option 入口。 */
  private boolean handleRoutedPointerDown(
      UiPositionHitRouterV1.LayerV1 layer, InputEventAPI event) {
    return positionHitRouter.dispatchPointerDown(
        layer, event, actionId -> optionSelected("", actionId));
  }

  private boolean chartPointerWithinPlot(float pointerX, float pointerY) {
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
  private boolean handleChartScroll(InputEventAPI event) {
    if (event == null
        || event.isConsumed()
        || !event.isMouseScrollEvent()
        || !isCommodityWorkspaceActive()
        || numericInputTarget != null
        || exitPlanModalOpen
        || !workstationChartVisible
        || navigation.current() != WorkspaceId.INSTRUMENT
        || !chartPointerWithinPlot(event.getX(), event.getY())) {
      return false;
    }
    int wheel = event.getEventValue();
    if (wheel == 0) {
      return false;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles = currentChartCandles();
    if (candles.isEmpty()) {
      return false;
    }
    ensureChartViewport(workstationChartInstrumentId, candles.size());
    boolean control = chartControlDown(event);
    boolean shift = chartShiftDown(event);
    float xAnchor =
        Math.max(
            0f, Math.min(1f, (event.getX() - lastChartDrawX) / Math.max(1f, lastChartDrawWidth)));
    float yAnchor =
        Math.max(
            0f,
            Math.min(1f, (event.getY() - lastChartDrawBottom) / Math.max(1f, lastChartDrawHeight)));
    if (control) {
      updateChartViewportWithoutRebuild(chartViewport.zoomAt(xAnchor, wheel > 0));
      PriceChartRenderSeriesV1 series = chartRenderSeries(candles);
      chartPriceViewport =
          chartPriceViewport.zoomAt(
              yAnchor, wheel > 0, series.renderMinimumRaw(), series.renderMaximumRaw());
    } else if (shift) {
      updateChartViewportWithoutRebuild(chartViewport.zoomAt(xAnchor, wheel > 0));
    } else {
      PriceChartRenderSeriesV1 series = chartRenderSeries(candles);
      chartPriceViewport =
          chartPriceViewport.zoomAt(
              yAnchor, wheel > 0, series.renderMinimumRaw(), series.renderMaximumRaw());
    }
    clearChartHover();
    refreshChartReadoutLabel();
    refreshChartIndicatorLegendLabel();
    refreshChartAxisLabels();
    refreshChartPriceAxisLabels();
    return true;
  }

  /**
   * 嵌套区域面板不保证收到引擎滚轮事件；父工作台保留同一 retained K 线根作为兜底入口。
   *
   * <p>子区域先处理并消费时这里不会重复执行；仅当事件仍未被消费且当前图表已安装时转发一次。
   */
  private boolean dispatchStockPriceChartWheel(InputEventAPI event) {
    if (event == null
        || event.isConsumed()
        || event.isRepeat()
        || !event.isMouseScrollEvent()
        || !nativeWorkstation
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
    UiInputEventV1 wheel = StarsectorUiInputMapperV1.wheel(event, position);
    return wheel != null && priceChartUiRoot.dispatchInput(wheel);
  }

  private static boolean chartControlDown(InputEventAPI event) {
    return event.isCtrlDown()
        || Keyboard.isKeyDown(Keyboard.KEY_LCONTROL)
        || Keyboard.isKeyDown(Keyboard.KEY_RCONTROL);
  }

  private static boolean chartShiftDown(InputEventAPI event) {
    return event.isShiftDown()
        || Keyboard.isKeyDown(Keyboard.KEY_LSHIFT)
        || Keyboard.isKeyDown(Keyboard.KEY_RSHIFT);
  }

  /** 滚轮缩放只改变本地视口，当前区域下一帧即可重绘，不重建 Tooltip 控件树。 */
  private void updateChartViewportWithoutRebuild(PriceChartViewportV1 next) {
    if (next.equals(chartViewport)) {
      return;
    }
    chartViewport = next;
    clearChartHover();
  }

  @Override
  public void buttonPressed(Object buttonId) {
    optionSelected("", buttonId);
  }

  @Override
  public void optionSelected(String optionText, Object optionData) {
    if (workstationClosing) {
      return;
    }
    try {
      logUiSummary("action=" + safeActionId(optionData));
      logUiDetailed(
          "actionClass=" + (optionData == null ? "null" : optionData.getClass().getName()));
      handleOptionSelected(optionText, optionData);
    } catch (RuntimeException | LinkageError failure) {
      recoverFromUiFailure("action-" + safeActionId(optionData), failure);
    }
  }

  /**
   * UI 回调的最终异常边界。
   *
   * <p>引擎按钮回调抛出的异常会直接终止游戏主循环。这里先关闭可能处于半构建状态的模态层， 再尝试一次受保护的渲染；渲染再次失败时只留下已清理状态和压缩诊断，不允许异常继续逃逸。
   */
  private void recoverFromUiFailure(String operation, Throwable failure) {
    logUiWarning("ui recovery operation=" + operation, failure);
    completeEntryMotion("ui-error");
    numericInputTarget = null;
    numericInputDraft = "";
    numericInputError = null;
    numericInputUiRoot = null;
    numericInputView = null;
    exitPlanUiRoot = null;
    exitPlanPanelView = null;
    exitPlanModalOpen = false;
    companyCatalogMigrationUiRoot = null;
    companyCatalogMigrationModalOpen = false;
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
      }
    } catch (RuntimeException | LinkageError cleanupFailure) {
      logUiWarning("ui recovery cleanup failed", cleanupFailure);
    } finally {
      numericInputModalHost = null;
      exitPlanModalHost = null;
      companyCatalogMigrationModalHost = null;
    }
    try {
      setFeedback(
          label("sxb.ui.action.failed", "The interface action failed; no order was submitted."),
          true);
    } catch (RuntimeException | LinkageError feedbackFailure) {
      logUiWarning("ui recovery feedback failed", feedbackFailure);
    }
    try {
      render();
    } catch (RuntimeException | LinkageError renderFailure) {
      workstationRebuildPending = true;
      logUiWarning("ui recovery render failed", renderFailure);
    }
  }

  private void handleOptionSelected(String optionText, Object optionData) {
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
      renderLocal();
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
      renderLocal();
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
      renderLocal();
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
      renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_EXIT_PLAN_BASIS_PREFIX)) {
      exitPlanTriggerBasis =
          ExitPlanTriggerBasis.parse(
              ((String) optionData).substring(OPTION_EXIT_PLAN_BASIS_PREFIX.length()));
      exitPlanPriceDraft = defaultExitPlanPriceText();
      exitPlanError = null;
      renderLocal();
      return;
    }
    if (OPTION_EXIT_PLAN_PRICE_EDIT.equals(optionData)) {
      openNumericInput(NumericInputTarget.EXIT_PLAN_PRICE);
      return;
    }
    if (OPTION_EXIT_PLAN_PERCENT_EDIT.equals(optionData)) {
      openNumericInput(NumericInputTarget.EXIT_PLAN_PERCENT);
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
      renderLocal();
      return;
    }
    if (OPTION_EXIT_PLAN_TIF_DAY.equals(optionData)
        || OPTION_EXIT_PLAN_TIF_GTC.equals(optionData)) {
      orderTimeInForce =
          OPTION_EXIT_PLAN_TIF_DAY.equals(optionData) ? TimeInForce.DAY : TimeInForce.GTC;
      renderLocal();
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
      renderLocal();
      return;
    }
    if (OPTION_TICKET_COVER.equals(optionData)) {
      if (ticketSide == TicketSide.BUY) {
        ticketFinancing =
            ticketFinancing == TicketFinancing.SHORT_CLOSE
                ? TicketFinancing.CASH
                : TicketFinancing.SHORT_CLOSE;
      }
      renderLocal();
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
      renderLocal();
      return;
    }
    if (OPTION_TICKET_CYCLE_MODE.equals(optionData)) {
      ticketMode = ticketMode.next();
      if (ticketMode == TicketMode.STOP) {
        ticketSide = TicketSide.SELL;
        ticketFinancing = TicketFinancing.CASH;
      }
      orderPriceDraft = "";
      renderLocal();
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
      renderLocal();
      return;
    }
    if (OPTION_TICKET_AUTO_BATCH.equals(optionData)) {
      ticketAutoBatch = !ticketAutoBatch;
      if (ticketAutoBatch) {
        orderTimeInForce = TimeInForce.GTC;
      }
      renderLocal();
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
      renderLocal();
      return;
    }
    if (OPTION_TICKET_FILL_QUANTITY.equals(optionData)) {
      fillTicketQuantityToPosition();
      renderLocal();
      return;
    }
    if (OPTION_TICKET_QUANTITY_EDIT.equals(optionData)) {
      openNativeQuantityEditor();
      return;
    }
    if (OPTION_TICKET_QUANTITY_MINUS.equals(optionData)
        || OPTION_TICKET_QUANTITY_PLUS.equals(optionData)) {
      adjustTicketQuantity(OPTION_TICKET_QUANTITY_MINUS.equals(optionData) ? -1L : 1L);
      renderLocal();
      return;
    }
    if (OPTION_TICKET_PRICE_EDIT.equals(optionData)) {
      openNativePriceEditor();
      return;
    }
    if (OPTION_TICKET_PRICE_LAST.equals(optionData)) {
      fillConditionalPriceToCurrentMark();
      renderLocal();
      return;
    }
    if (OPTION_TICKET_PRICE_MINUS.equals(optionData)
        || OPTION_TICKET_PRICE_PLUS.equals(optionData)) {
      adjustConditionalPrice(OPTION_TICKET_PRICE_MINUS.equals(optionData) ? -1L : 1L);
      renderLocal();
      return;
    }
    if (OPTION_CHART_LINE.equals(optionData) || OPTION_CHART_CANDLE.equals(optionData)) {
      chartMode = OPTION_CHART_LINE.equals(optionData) ? ChartMode.LINE : ChartMode.CANDLE;
      clearChartHover();
      renderLocal();
      return;
    }
    if (OPTION_CHART_RESET.equals(optionData)) {
      chartViewport = chartViewport.reset();
      chartPriceViewport = PriceChartPriceViewportV1.initial();
      chartViewportPreset = null;
      clearChartHover();
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
      return;
    }
    if (OPTION_CHART_FOLLOW.equals(optionData)) {
      chartViewport = chartViewport.followLatest();
      clearChartHover();
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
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
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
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
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
      return;
    }
    if (OPTION_CHART_INDICATOR_CYCLE.equals(optionData)) {
      chartIndicator =
          isCommodityWorkspaceActive()
              ? PriceChartIndicatorV1.NONE
              : nextChartIndicator(chartIndicator);
      clearChartHover();
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
      return;
    }
    if (OPTION_CHART_VOLUME.equals(optionData)
        || OPTION_CHART_MACD.equals(optionData)
        || OPTION_CHART_KDJ.equals(optionData)) {
      if (isCommodityWorkspaceActive()) {
        chartIndicator = PriceChartIndicatorV1.NONE;
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
        return;
      }
      if (OPTION_CHART_VOLUME.equals(optionData)) {
        chartVolumeVisible = !chartVolumeVisible;
        clearChartHover();
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
        return;
      }
      chartIndicator =
          OPTION_CHART_MACD.equals(optionData)
              ? PriceChartIndicatorV1.MACD
              : PriceChartIndicatorV1.KDJ;
      clearChartHover();
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
      return;
    }
    if (OPTION_CHART_MODE_CYCLE.equals(optionData)) {
      chartMode = chartMode == ChartMode.CANDLE ? ChartMode.LINE : ChartMode.CANDLE;
      clearChartHover();
      renderLocal();
      return;
    }
    if (OPTION_MARKET_PREVIOUS_PAGE.equals(optionData)) {
      shiftMarketPage(-1);
      return;
    }
    if (OPTION_MARKET_NEXT_PAGE.equals(optionData)) {
      shiftMarketPage(1);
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
      renderLocal();
      return;
    }
    if (OPTION_MARKET_SORT_CHANGE.equals(optionData)
        || OPTION_MARKET_SORT_MARKET_CAP.equals(optionData)) {
      marketSort =
          OPTION_MARKET_SORT_CHANGE.equals(optionData) ? MarketSort.CHANGE : MarketSort.MARKET_CAP;
      marketRegionRebuildRequested = true;
      marketPage = 0;
      marketScreenerPage = 0;
      renderLocal();
      return;
    }
    if (OPTION_MARKET_GROUP_FACTION.equals(optionData)) {
      marketGroupByFaction = !marketGroupByFaction;
      marketPage = 0;
      marketScreenerPage = 0;
      marketRegionRebuildRequested = true;
      renderLocal();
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
        renderLocal();
      }
      return;
    }
    if (OPTION_MARKET_SCREENER_PREVIOUS.equals(optionData)) {
      shiftMarketScreenerPage(-1);
      return;
    }
    if (OPTION_MARKET_SCREENER_NEXT.equals(optionData)) {
      shiftMarketScreenerPage(1);
      return;
    }
    if (OPTION_MARKET_SCREENER_CLEAR_SECTOR.equals(optionData)) {
      if (marketSectorFilter != null) {
        marketSectorFilter = null;
        marketScreenerPage = 0;
        renderLocal();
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
      renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_MARKET_SCREENER_SELECT_PREFIX)) {
      selectedCommodityKey = null;
      selectInstrument(
          ((String) optionData).substring(OPTION_MARKET_SCREENER_SELECT_PREFIX.length()));
      renderLocal();
      return;
    }
    if (OPTION_COMPANY_SEARCH_APPLY.equals(optionData)) {
      companyListPage = 0;
      if (refreshCompanyRailContentInPlace()) {
        return;
      }
      marketRegionRebuildRequested = true;
      renderLocal();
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
      if (companyRailView != null) {
        companyRailView.setSearchText("");
      }
      if (refreshCompanyRailContentInPlace()) {
        return;
      }
      marketRegionRebuildRequested = true;
      renderLocal();
      return;
    }
    if (OPTION_ORDER_FILTER_CYCLE.equals(optionData)) {
      orderFilter = orderFilter.next();
      selectedOrderId = null;
      renderLocal();
      return;
    }
    if (OPTION_ORDER_HISTORY_TOGGLE.equals(optionData)) {
      terminalOrderHistory = !terminalOrderHistory;
      orderFilter = OrderFilter.ALL;
      selectedOrderId = null;
      renderLocal();
      return;
    }
    if (optionData instanceof String
        && ((String) optionData).startsWith(OPTION_SELECT_ORDER_PREFIX)) {
      selectedOrderId = ((String) optionData).substring(OPTION_SELECT_ORDER_PREFIX.length());
      openCompactInspector();
      renderLocal();
      return;
    }
    if (OPTION_ACCOUNT_ACTIVITY_PREVIOUS.equals(optionData)) {
      accountActivityPage = Math.max(0, accountActivityPage - 1);
      renderLocal();
      return;
    }
    if (OPTION_ACCOUNT_ACTIVITY_NEXT.equals(optionData)) {
      accountActivityPage++;
      renderLocal();
      return;
    }
    if (OPTION_COMPANY_NEWS_PREVIOUS.equals(optionData)) {
      companyNewsPage = Math.max(0, companyNewsPage - 1);
      renderLocal();
      return;
    }
    if (OPTION_COMPANY_NEWS_NEXT.equals(optionData)) {
      companyNewsPage++;
      renderLocal();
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
        renderLocal();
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
      renderLocal();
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
      render();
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
      render();
      return;
    }
    if (OPTION_TOGGLE_INSPECTOR.equals(optionData)) {
      workstationInspectorOpen = !workstationInspectorOpen;
      workstationRebuildPending = nativeWorkstation;
      renderLocal();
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
      render();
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
      openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType.MARKET_BUY);
      return;
    }
    if (OPTION_CUSTOM_MARKET_SELL.equals(optionData)) {
      openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType.MARKET_SELL);
      return;
    }
    if (OPTION_CUSTOM_LIMIT_BUY.equals(optionData)) {
      openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType.LIMIT_BUY);
      return;
    }
    if (OPTION_CUSTOM_LIMIT_SELL.equals(optionData)) {
      openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType.LIMIT_SELL);
      return;
    }
    if (OPTION_CUSTOM_STOP_SELL.equals(optionData)) {
      openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType.STOP_SELL);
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
      openCustomCreditsDialog(true);
      return;
    }
    if (OPTION_CUSTOM_WITHDRAW.equals(optionData)) {
      openCustomCreditsDialog(false);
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
      renderLocal();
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
      renderLocal();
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
      renderLocal();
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
      render();
      return;
    }
    if (OPTION_COMMODITY_QUANTITY_EDIT.equals(optionData)) {
      openCommodityQuantityEditor();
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
      renderLocal();
      return;
    }
    if (OPTION_CLOSE.equals(optionData)) {
      closeWorkstation();
      return;
    }
    logUiWarning("unhandled action=" + safeActionId(optionData), null);
    setFeedback(
        label("sxb.ui.action.unhandled", "This control is not connected in the current build."),
        true);
    renderLocal();
  }

  private static boolean isExitPlanAction(Object optionData) {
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

  /** 打开票据键盘数值输入，不创建嵌套 CustomVisualDialog。 */
  private void openNumericInput(NumericInputTarget target) {
    if (companyRailUiRoot != null) {
      companyRailUiRoot.requestFocus(null);
    }
    numericInputTarget = Objects.requireNonNull(target, "target");
    switch (target) {
      case QUANTITY:
        numericInputDraft = orderQuantityDraft;
        break;
      case PRICE:
        numericInputDraft = orderPriceDraft;
        break;
      case EXIT_PLAN_PRICE:
        numericInputDraft = exitPlanPriceDraft;
        break;
      case EXIT_PLAN_PERCENT:
        numericInputDraft = exitPlanPercentDraft;
        break;
      case CREDITS_DEPOSIT:
        numericInputDraft = Long.toString(tradingSettings.walletDepositCredits());
        break;
      case CREDITS_WITHDRAW:
        numericInputDraft = Long.toString(tradingSettings.walletWithdrawalCredits());
        break;
      default:
        throw new AssertionError("unreachable numeric input target");
    }
    numericInputError = null;
    escapeWasDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    renderLocal();
  }

  private String numericInputTitle() {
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
  private TextInputStateV1.ModeV1 numericInputMode() {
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

  private void numericInputTextChanged(String value) {
    numericInputDraft = value == null ? "" : value;
    numericInputError = null;
    refreshNumericInputOverlay();
  }

  private String numericInputPrompt() {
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

  private void confirmNumericInput() {
    try {
      NumericInputTarget target = numericInputTarget;
      if (target == null) {
        return;
      }
      if (numericInputView != null) {
        numericInputDraft = numericInputView.text().trim();
      }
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
      render();
    } catch (IllegalArgumentException failure) {
      numericInputError =
          numericInputTarget == NumericInputTarget.QUANTITY
              ? quantityInputErrorMessage()
              : label(
                  "sxb.ui.input.invalid",
                  "The value is invalid. Check the amount, quantity, and decimal places.");
      refreshNumericInputOverlay();
    }
  }

  private void finishNumericInput() {
    numericInputTarget = null;
    numericInputDraft = "";
    numericInputError = null;
    numericInputUiRoot = null;
    numericInputView = null;
  }

  private void cancelNumericInput() {
    numericInputTarget = null;
    numericInputDraft = "";
    numericInputError = null;
    numericInputUiRoot = null;
    numericInputView = null;
    renderLocal();
  }

  private static String safeActionId(Object optionData) {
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

  private void logUiSummary(String message) {
    uiRuntimeLog.summary(message);
  }

  private void logUiDetailed(String message) {
    uiRuntimeLog.detailed(message);
  }

  private void logUiWarning(String message, Throwable failure) {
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
  private void exportDiagnostics() {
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
    render();
  }

  @Override
  public void optionMousedOver(String optionText, Object optionData) {
    // 终端没有依赖悬停的隐藏状态；所有命令都必须显式选择。
  }

  @Override
  public void advance(float amount) {
    if (!nativeWorkstation || dialog == null || Global.getSector() == null || workstationClosing) {
      return;
    }
    try {
      advanceFrame();
    } catch (RuntimeException | LinkageError failure) {
      recoverFromUiFailure("advance", failure);
    }
  }

  private void advanceFrame() {
    if (workstationRebuildPending) {
      workstationRebuildPending = false;
      rebuildWorkstation();
      return;
    }
    if (entryTitleMotionActive()) {
      long nowNanos = System.nanoTime();
      float deltaSeconds =
          lastEntryTitleAdvanceNanos == Long.MIN_VALUE
              ? 0f
              : Math.min(
                  0.1f, Math.max(0f, (nowNanos - lastEntryTitleAdvanceNanos) / 1_000_000_000f));
      lastEntryTitleAdvanceNanos = nowNanos;
      entryTitleMotion.advance(deltaSeconds);
      if (Keyboard.isKeyDown(Keyboard.KEY_ESCAPE)) {
        escapeWasDown = true;
        completeEntryMotion("escape");
        return;
      }
      applyEntryMainOpacity();
      if (entryTitleMotionActive()) {
        return;
      }
      logEntryMotionCompleted("timer");
    }
    releaseStaleRetainedPointerCaptures();
    if (numericInputTarget != null || exitPlanModalOpen) {
      // 浮层由 InputEventAPI 单次转发；这里继续轮询会让 Enter/Esc 重复执行或关闭主终端。
      return;
    }
    pollChartPointerInput();
    updateHoveredWorkstationRegion();
    boolean escapeDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    if (escapeDown && !escapeWasDown) {
      escapeWasDown = true;
      closeWorkstation();
      return;
    }
    escapeWasDown = escapeDown;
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
        logUiDetailed("campaignClockAdvance=true");
      }
      lastWorkstationClockTimestamp = timestamp;
      refreshWorkstationHeaderLabels();
    }
    boolean marketClockChanged = marketClockNeedsAdvance(timestamp);
    if (marketClockChanged) {
      runtimeProvider.advanceMarketClock(StarsectorCampaignTime.normalizeTimestamp(timestamp));
    }
    boolean runtimeChanged = marketClockChanged && committedRuntimeChanged();
    boolean productQuotesRefreshed =
        (productQuoteRefreshRequested || (runtimeChanged && isProductQuoteVisible()))
            && refreshProductQuotes(false);
    boolean commodityBookRefreshed =
        (commodityBookRefreshRequested || (productQuotesRefreshed && isCommodityDetailActive()))
            && refreshCommodityBook(false);
    boolean dividendViewRefreshed =
        (dividendRefreshRequested || (runtimeChanged && isDividendWorkspaceActive()))
            && refreshDividendView(false);
    if (!refreshPulse) {
      if (productQuotesRefreshed || commodityBookRefreshed || dividendViewRefreshed) {
        refreshWorkstationDataRegions();
      }
      return;
    }
    if (runtimeChanged) {
      refreshEconomySnapshot(false);
      CommittedSnapshotV1 previousRuntime = runtimeSnapshot.orElse(null);
      runtimeSnapshot = renderRuntimeSession(nativeWorkstation ? null : dialog.getTextPanel());
      logRuntimeDataChange(previousRuntime, runtimeSnapshot.orElse(null));
    }
    if (runtimeChanged
        || productQuotesRefreshed
        || commodityBookRefreshed
        || dividendViewRefreshed) {
      refreshWorkstationDataRegions();
    }
  }

  /** 主键已物理抬起但释放事件未抵达子面板时，主动结束悬挂的拖动并提交一次。 */
  private void releaseStaleRetainedPointerCaptures() {
    UiRoot[] roots = {
      tradingInspectorUiRoot,
      staleInspectorUiRoot,
      readOnlyDataUiRoot,
      priceChartUiRoot,
      marketScreenerUiRoot,
      marketRailUiRoot,
      marketWatchToggleUiRoot,
      companyRailUiRoot,
      companyResearchUiRoot,
      contextHeaderUiRoot,
      workstationHeaderUiRoot,
      numericInputUiRoot,
      exitPlanUiRoot,
      companyCatalogMigrationUiRoot
    };
    boolean anyCapture = false;
    for (UiRoot root : roots) {
      if (root != null && root.hasPointerCapture()) {
        anyCapture = true;
        break;
      }
    }
    if (!anyCapture) {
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
    for (UiRoot root : roots) {
      if (root != null && root.hasPointerCapture()) {
        root.releasePointerCapture();
      }
    }
  }

  /** 仅在市场日/日内 tick 目标变化或展示状态落后时请求一次时钟推进。 */
  private boolean marketClockNeedsAdvance(long timestamp) {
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

  private void refreshWorkstationHeaderLabels() {
    if (workstationHeaderView != null) {
      workstationHeaderView.setContent(workstationHeaderContent(workstationHeaderNavigation));
      workstationHeaderView.setPauseControl(campaignTimeControlLabel(), campaignTimePaused());
      workstationHeaderLayoutDirty = true;
    }
  }

  private String[] campaignClockLines() {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      return new String[] {
        label("sxb.ui.clock.date_unavailable", "DATE --"),
        label("sxb.ui.clock.time_unavailable", "--:--")
      };
    }
    CampaignClockAPI clock = Global.getSector().getClock();
    String date = clock.getDateString();
    if (date == null || date.isEmpty()) {
      date = clock.getCycle() + "-" + clock.getMonth() + "-" + clock.getDay();
    }
    int minute = 0;
    Calendar calendar = clock.getCal();
    if (calendar != null) {
      minute = calendar.get(Calendar.MINUTE);
    }
    return new String[] {
      date, String.format(java.util.Locale.ROOT, "%02d:%02d", clock.getHour(), minute)
    };
  }

  private void refreshWorkstationDataRegions() {
    if (!nativeWorkstation || workstationRegions.isEmpty()) {
      render();
      return;
    }
    refreshWorkstationHeaderLabels();
    Optional<CommittedSnapshotV1> displayed = displaySnapshot();
    CommittedSnapshotV1 currentSnapshot = displayed.orElse(null);
    boolean snapshotPresent = displayed.isPresent();
    String fingerprint = workstationDataFingerprint();
    boolean localStateChanged = !Objects.equals(fingerprint, lastWorkstationDataFingerprint);
    if (snapshotPresent == lastWorkstationSnapshotPresent
        && currentSnapshot == lastWorkstationDataSnapshot
        && !localStateChanged) {
      return;
    }
    lastWorkstationDataFingerprint = fingerprint;
    lastWorkstationDataSnapshot = currentSnapshot;
    lastWorkstationSnapshotPresent = snapshotPresent;
    long startedNanos = System.nanoTime();
    if (workstationShowMarketWatch
        && (marketRegionRebuildRequested || localStateChanged || !updateWorkstationMarketRows())) {
      rebuildWorkstationRegion(WorkstationRegionId.MARKET);
      marketRegionRebuildRequested = false;
    }
    if (localStateChanged) {
      rebuildWorkstationRegion(WorkstationRegionId.QUOTE);
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
      rebuildWorkstationRegion(WorkstationRegionId.TICKET);
    } else {
      refreshWorkstationQuoteRegion();
      if (navigation.current() == WorkspaceId.INSTRUMENT) {
        refreshChartDynamicLabels();
      } else if (isSecondaryWorkspace(navigation.current())) {
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
        rebuildWorkstationRegion(WorkstationRegionId.TICKET);
      }
    }
    logUiDetailed("regionRefresh elapsedMs=" + ((System.nanoTime() - startedNanos) / 1_000_000L));
  }

  /**
   * 行情详情是高频更新区，已经建立的标签树不能在每个 tick 重新挂载。
   *
   * <p>首次进入交易页仍由完整布局创建标签；后续只更新稳定的单行文本。切换工作区或布局失效时 才走区域重建，避免宿主保留旧 Tooltip 后形成肉眼可见的双层文字。
   */
  private void refreshWorkstationQuoteRegion() {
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
    if (navigation.current() == WorkspaceId.INSTRUMENT
        && quotePanelState != null
        && displaySnapshot().isPresent()) {
      updateStableQuotePanel(quotePanelState.tooltip, displaySnapshot().get(), quote.width());
      return;
    }
    rebuildWorkstationRegion(WorkstationRegionId.QUOTE);
  }

  /**
   * 在既有 250ms 刷新节拍内读取一次商品报价。
   *
   * <p>筛选、选择、刷新按钮和绘制事件只设置请求位；native owner-thread 调用只发生在这里，避免每个 UI 事件访问运行时。
   */
  private boolean refreshProductQuotes(boolean force) {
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
    String before = productQuoteFingerprint();
    Optional<ProductQuoteUiProvider.ProductQuoteUiViewV1> next =
        productQuoteProvider
            .get()
            .read(requestedKey, requestedKey == null ? 0 : PRODUCT_QUOTE_HISTORY_DAYS);
    productQuoteView = next;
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
    return !Objects.equals(before, productQuoteFingerprint());
  }

  private static boolean containsCommodity(
      ProductQuoteUiProvider.ProductQuoteUiViewV1 view,
      ProductQuoteUiProvider.ProductQuoteKeyV1 key) {
    for (ProductQuoteUiProvider.ProductQuoteV1 quote : view.quotes()) {
      if (quote.key().equals(key)) {
        return true;
      }
    }
    return false;
  }

  /** 股票订单动作只允许在股票相关筛选下进入。 */
  private boolean allowsEquityOrderActions() {
    return assetFilter != AssetFilter.FUTURES;
  }

  private boolean isProductQuoteVisible() {
    return isCommodityWorkspaceActive();
  }

  private boolean isCommodityDetailActive() {
    return selectedCommodityKey != null;
  }

  private boolean isCommodityWorkspaceActive() {
    return isCommodityDetailActive()
        || (assetFilter == AssetFilter.FUTURES
            && (navigation.current() == WorkspaceId.MARKETS
                || navigation.current() == WorkspaceId.INSTRUMENT));
  }

  private Optional<ProductQuoteUiProvider.ProductQuoteV1> selectedCommodityQuote() {
    if (!productQuoteView.isPresent() || selectedCommodityKey == null) {
      return Optional.empty();
    }
    for (ProductQuoteUiProvider.ProductQuoteV1 quote : productQuoteView.get().quotes()) {
      if (quote.key().equals(selectedCommodityKey)) {
        return Optional.of(quote);
      }
    }
    return Optional.empty();
  }

  /** 在既有刷新节拍内读取选中商品的 book；空 book 是合法状态，不伪造持仓。 */
  private boolean refreshCommodityBook(boolean force) {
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
  private Optional<LiveRuntimeClientV1.CommodityBookPositionV1> selectedCommodityPosition() {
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

  private long commodityQuantityOrZero() {
    try {
      return PLAYER_NUMERIC_INPUT.parseQuantity(commodityQuantityDraft);
    } catch (IllegalArgumentException failure) {
      return 0L;
    }
  }

  private void openCommodityQuantityEditor() {
    if (STOCK_ONLY_PRODUCT_SCOPE) {
      return;
    }
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            240f,
            productLabel("sxb.ui.input.quantity_title", "Commodity quantity", "商品数量"),
            productLabel(
                "sxb.ui.input.quantity_prompt", "Enter a whole number of units.", "输入整数单位数量。"),
            commodityQuantityDraft,
            label("sxb.ui.command.submit", "Confirm"),
            label("sxb.ui.command.cancel", "Cancel"),
            label(
                "sxb.ui.input.invalid",
                "The value is invalid. Check the amount, quantity, and decimal places."),
            value -> {
              long quantity = PLAYER_NUMERIC_INPUT.parseQuantity(value);
              commodityQuantityDraft = Long.toString(quantity);
              commodityPreview = Optional.empty();
              commodityActionMessage = null;
            });
    input.setOnDismissed(this::restoreWorkstationAfterInput);
    dialog.showCustomVisualDialog(460f, 280f, input);
  }

  private void previewCommodityOpen() {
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
    render();
  }

  private void previewCommodityClose() {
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
    render();
  }

  private void confirmCommodityPreview() {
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
    render();
  }

  private void setCommodityFeedback(String message, boolean error) {
    commodityActionMessage = message;
    commodityActionMessageError = error;
    if (error) {
      setFeedback(message, true);
    }
  }

  /** 在既有刷新节拍内读取一次 NPC 分红视图，点击事件只设置请求位。 */
  private boolean refreshDividendView(boolean force) {
    if (!dividendUiProvider.isPresent()) {
      return false;
    }
    if (!force && !dividendRefreshRequested && !isDividendWorkspaceActive()) {
      return false;
    }
    String before = dividendUiFingerprint();
    if (STOCK_ONLY_PRODUCT_SCOPE) {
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

  private boolean isDividendWorkspaceActive() {
    return navigation.current() == WorkspaceId.COMPANY_RESEARCH && dividendUiProvider.isPresent();
  }

  private String dividendUiFingerprint() {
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

  private Optional<DividendUiPresenterV1.PaymentViewV1> dividendPaymentView(String claimId) {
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

  private void selectDividendPayment(String claimId) {
    if (!dividendPaymentView(claimId).isPresent()) {
      setFeedback(
          productLabel(
              "sxb.ui.dividend.reason.not_pay_day", "Waiting for the payment day.", "等待支付日。"),
          true);
      render();
      return;
    }
    pendingDividendClaimId = claimId;
    dividendActionMessage = null;
    dividendActionMessageError = false;
    renderLocal();
  }

  private void confirmDividendPayment() {
    if (pendingDividendClaimId == null) {
      setFeedback(
          productLabel(
              "sxb.ui.dividend.reason.not_pay_day", "Waiting for the payment day.", "等待支付日。"),
          true);
      render();
      return;
    }
    if (!dividendCommandPort.isPresent()
        || !dividendPaymentView(pendingDividendClaimId).isPresent()) {
      pendingDividendClaimId = null;
      dividendActionMessage =
          productLabel(
              "sxb.ui.dividend.reason.not_pay_day", "Waiting for the payment day.", "等待支付日。");
      dividendActionMessageError = true;
      render();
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
    render();
  }

  private String dividendRejectedText(String reasonCode) {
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

  private String productQuoteFingerprint() {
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

  private String commodityBookFingerprint() {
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

  private String productLabel(String key, String englishFallback, String chineseFallback) {
    String fallback =
        localization.requestedLocale().toLowerCase(Locale.ROOT).startsWith("zh")
            ? chineseFallback
            : englishFallback;
    return label(key, fallback);
  }

  private static boolean isCommodityChartPeriod(PriceChartPeriodV1 period) {
    return period == PriceChartPeriodV1.DAY
        || period == PriceChartPeriodV1.WEEK
        || period == PriceChartPeriodV1.MONTH
        || period == PriceChartPeriodV1.QUARTER
        || period == PriceChartPeriodV1.HALF_YEAR
        || period == PriceChartPeriodV1.YEAR;
  }

  private static PriceChartPeriodV1 nextCommodityChartPeriod(PriceChartPeriodV1 current) {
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

  /**
   * 当前快照变化时只更新图表文本，不替换图表区域组件树。原生 GL 图每帧直接读取最新快照； 频繁 remove/add TooltipMakerAPI
   * 会在高速时间下留下未清除的旧文本并触发主线程卡顿。
   */
  private void refreshChartDynamicLabels() {
    refreshChartReadoutLabel();
    refreshChartIndicatorLegendLabel();
    refreshChartAxisLabels();
    refreshChartPriceAxisLabels();
  }

  /** 从同一已提交快照经 Rust ABI77 派生或复用最多 20 条风险/市场/订单事件。 */
  private RiskEventTimelineViewV1 riskTimeline(CommittedSnapshotV1 snapshot) {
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
  private String currentRiskStateCode(CommittedSnapshotV1 snapshot) {
    return riskStateText(snapshot);
  }

  /** 生成本地选择与产品视图指纹；不变运行时数据由快照引用单独比较。 */
  private String workstationDataFingerprint() {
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

  private boolean updateWorkstationMarketRows() {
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
    if (navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
      return updateWorkstationCompanyRows();
    }
    if (assetFilter == AssetFilter.FUTURES) {
      return updateCommodityMarketRows();
    }
    Optional<CommittedSnapshotV1> displayed = displaySnapshot();
    if (!displayed.isPresent()) {
      return false;
    }
    CommittedSnapshotV1 current = displayed.get();
    if (!workstationMarketUniverse.equals(current.markets().keySet())) {
      return false;
    }
    if (assetFilter == AssetFilter.POSITIONS
        && !workstationPositionUniverse.equals(heldInstrumentIds(current))) {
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
              marketWatchNameText(instrumentId), Math.max(1f, columns.nameWidth() - 2f));
      String change =
          workstationMarketContent.shortenString(
              marketWatchChangeText(current, instrumentId, market),
              Math.max(1f, columns.changeWidth() - 2f));
      if (name == null || name.isEmpty()) {
        name = marketWatchNameText(instrumentId);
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
        logUiDetailed(
            "marketRow instrument="
                + instrumentSectorCode(instrumentId)
                + " old=\""
                + previousText
                + "\" new=\""
                + nextText
                + "\"");
      }
      boolean selected = instrumentId.equals(selectedInstrumentId);
      Color rowColor =
          selected ? WORKSTATION_ACCENT : marketChangeColor(current, instrumentId, market);
      nameLabel.setColor(rowColor);
      changeLabel.setColor(rowColor);
      if (button.isChecked() != selected) {
        button.setChecked(selected);
      }
    }
    if (changedRows > 0) {
      logUiSummary("marketRowsChanged=" + changedRows);
    }
    return true;
  }

  /** 商品行只原地更新真实报价文本；集合变化时交回区域重建。 */
  private boolean updateCommodityMarketRows() {
    if (!productQuoteView.isPresent()) {
      return false;
    }
    List<ProductQuoteUiProvider.ProductQuoteV1> quotes =
        limited(productQuoteView.get().quotes(), MAX_RENDERED_WATCHLIST_ROWS);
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
      String text = commodityMarketRowText(quote);
      String identity = quote.key().identity();
      if (!text.equals(workstationMarketButtonTexts.get(identity))) {
        button.setText(text);
        workstationMarketButtonTexts.put(identity, text);
        changed++;
      }
      boolean selected = selectedCommodityKey != null && selectedCommodityKey.equals(quote.key());
      if (button.isChecked() != selected) {
        button.setChecked(selected);
      }
    }
    if (changed > 0) {
      logUiSummary("commodityRowsChanged=" + changed);
    }
    return true;
  }

  private static boolean sameStringKeys(List<String> expected, Map<String, ButtonAPI> actual) {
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

  /** 返回行情行的名称列内容；涨跌列由独立 Label 固定在共享像素列。 */
  private String marketWatchNameText(String instrumentId) {
    String prefix =
        (instrumentId.equals(selectedInstrumentId) ? "> " : "")
            + (marketGroupByFaction ? marketFactionGroupMarker(instrumentId) + " " : "");
    return prefix + compactInstrumentName(instrumentDisplayName(instrumentId), 10);
  }

  /** 返回行情行的周期涨跌文本；无真实参考价时明确显示不可用。 */
  private String marketWatchChangeText(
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

  private static MarketWatchColumnLayoutV1.Layout marketWatchColumnLayout(float rowWidth) {
    return MarketWatchColumnLayoutV1.resolve(Math.max(1f, rowWidth), MARKET_SPARKLINE_COLUMN_WIDTH);
  }

  private String marketFactionGroupMarker(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return "";
    }
    String faction = compactInstrumentName(factionDisplayName(company.identity().factionId()), 3);
    return faction.isEmpty() ? "" : "[" + faction + "]";
  }

  /** 返回所选周期收益；所有周期统一使用当前展示价和滚动/短历史回退参考价。 */
  private ViewV1 marketReturnSummary(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    if (marketPerformancePeriod == MarketPerformancePeriodV1.WEEK) {
      return weeklyMarketSummary(snapshot, instrumentId, market);
    }
    return periodReturnSummary(snapshot, instrumentId, market);
  }

  /** 周收益与其余周期共享同一投影，不再等待两个完整交易周。 */
  private ViewV1 weeklyMarketSummary(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    return periodReturnSummary(snapshot, instrumentId, market);
  }

  private ViewV1 periodReturnSummary(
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
    long displayPrice = market.snapshot().cleanMark().raw();
    Optional<List<CommittedPriceSampleV1>> history =
        readPriceHistoryResult(
            instrumentId,
            MARKET_PERFORMANCE_PERIOD_PROJECTION.historySampleLimit(marketPerformancePeriod));
    if (!history.isPresent()) {
      ViewV1 failed = MARKET_RETURN_PRESENTATION_PROJECTION.historyUnavailable(displayPrice);
      periodReturnSummaries.put(instrumentId, failed);
      return failed;
    }
    OptionalLong reference =
        periodReturnProjection.referencePriceRaw(
            history.get(), dayId, marketPerformancePeriod.lookbackDays());
    ViewV1 summary =
        reference.isPresent() && reference.getAsLong() > 0L
            ? MARKET_RETURN_PRESENTATION_PROJECTION.available(displayPrice, reference.getAsLong())
            : MARKET_RETURN_PRESENTATION_PROJECTION.insufficientHistory(displayPrice);
    periodReturnSummaries.put(instrumentId, summary);
    return summary;
  }

  /** 仅用当前游戏日从 tick 0 开始的已提交样本计算真实开盘涨跌。 */
  private ViewV1 currentSessionReturnSummary(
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

  private List<CommittedPriceSampleV1> readPriceHistoryDirect(String instrumentId) {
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

  private Optional<List<CommittedPriceSampleV1>> readPriceHistoryResult(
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

  private static String compactInstrumentName(String value, int maximumCodePoints) {
    String text = value == null ? "" : value.trim();
    int length = text.codePointCount(0, text.length());
    if (length <= maximumCodePoints) {
      return text;
    }
    int end = text.offsetByCodePoints(0, Math.max(1, maximumCodePoints - 1));
    return text.substring(0, end) + "…";
  }

  private Color marketChangeColor(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    ViewV1 summary = marketReturnSummary(snapshot, instrumentId, market);
    return summary.available()
        ? directionColor(summary.displayPriceRaw() - summary.referencePriceRaw())
        : WORKSTATION_TEXT;
  }

  private float marketButtonWidth() {
    WorkstationRegion region = workstationRegions.get(WorkstationRegionId.MARKET);
    return region == null ? 240f : WorkstationTextBudgetV1.availableWidth(region.width, 24f);
  }

  /** 无滚动列表只挂载当前高度实际能看到的行，避免被裁剪内容继续吞掉输入和排版时间。 */
  private static int marketRowCapacity(float height) {
    return Math.max(
        6, TradingListWindowV1.rowCapacity(height, 92f, 22f, MAX_RENDERED_WATCHLIST_ROWS));
  }

  private static int marketPageCount(List<String> allIds, int pageCapacity) {
    return TradingListWindowV1.pageCount(allIds.size(), Math.max(1, pageCapacity));
  }

  /** 切换行情表页码；数据集合和排序保持不变，只替换当前可见行。 */
  private void shiftMarketPage(int delta) {
    if (!nativeWorkstation
        || workstationLayout == null
        || !displaySnapshot().isPresent()
        || !workstationShowMarketWatch) {
      return;
    }
    if (navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
      int capacity =
          CompanyRailViewV1.rowCapacity(
              Math.max(1, Math.round(workstationLayout.marketWatch().height())),
              companyFiltersActive());
      List<String> allKeys = companySelectionKeys(displaySnapshot().get());
      int pageCount = marketPageCount(allKeys, capacity);
      int nextPage = Math.max(0, Math.min(pageCount - 1, companyListPage + delta));
      if (nextPage == companyListPage) {
        return;
      }
      companyListPage = nextPage;
      if (refreshCompanyRailContentInPlace()) {
        return;
      }
      marketRegionRebuildRequested = true;
      renderLocal();
      return;
    }
    int capacity = activeMarketRowCapacity();
    List<String> allIds = marketIdsForWatchlist(displaySnapshot().get());
    int pageCount = marketPageCount(allIds, capacity);
    int nextPage = Math.max(0, Math.min(pageCount - 1, marketPage + delta));
    if (nextPage == marketPage) {
      return;
    }
    marketPage = nextPage;
    marketRegionRebuildRequested = true;
    renderLocal();
  }

  private int activeMarketRowCapacity() {
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    if (marketRailUiRoot != null && marketRailView != null) {
      return MarketRailViewV1.rowCapacity(
          Math.max(1, Math.round(marketBounds.height())),
          navigation.current() != WorkspaceId.MARKETS);
    }
    return marketRowCapacity(marketBounds.height() - 12f);
  }

  private void rebuildWorkstationRegion(WorkstationRegionId id) {
    logUiDetailed("regionRebuild=" + id);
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
        if (navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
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
            && navigation.current() == WorkspaceId.INSTRUMENT
            && quotePanelState != null
            && displaySnapshot().isPresent()) {
          updateStableQuotePanel(quotePanelState.tooltip, displaySnapshot().get(), quote.width());
          break;
        }
        beginWorkstationRegion(WorkstationRegionId.QUOTE);
        buildWorkstationQuoteRegion(quote.x(), quote.y(), quote.width(), quote.height());
        break;
      case CHART:
        TradingWorkstationLayoutV1.Bounds chartBounds = workstationLayout.chart();
        beginWorkstationRegion(WorkstationRegionId.CHART);
        if (isSecondaryWorkspace(navigation.current())) {
          buildSecondaryWorkspaceContent(
              navigation.current(), chartBounds.x(), chartBounds.width(), chartBounds.height());
        } else if (navigation.current() == WorkspaceId.MARKETS) {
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

  private boolean committedRuntimeChanged() {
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

  private void logRuntimeDataChange(CommittedSnapshotV1 before, CommittedSnapshotV1 after) {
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

  private static boolean allMarksAreFallbackUnit(CommittedSnapshotV1 snapshot) {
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

  private String runtimeSnapshotSummary(CommittedSnapshotV1 snapshot) {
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

  private void toggleCampaignPause() {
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
    render();
    logUiSummary("campaignTime=" + (paused ? "paused" : "resumed"));
  }

  private boolean campaignTimePaused() {
    if (campaignPauseIntent != null) {
      return campaignPauseIntent.paused();
    }
    return Global.getSector() != null && Global.getSector().isPaused();
  }

  private String campaignTimeControlLabel() {
    return campaignTimePaused()
        ? label("sxb.ui.workstation.resume", "Resume")
        : label("sxb.ui.workstation.pause", "Pause");
  }

  private void captureCampaignTimeState() {
    if (campaignPauseIntent != null || Global.getSector() == null) {
      return;
    }
    campaignPauseIntent = new CampaignPauseIntentV1(Global.getSector().isPaused());
  }

  private void closeWorkstation() {
    if (workstationClosing) {
      return;
    }
    workstationClosing = true;
    escapeWasDown = true;
    logUiSummary("terminalClose");
    uiRuntimeLog.flush();
    if (nativeWorkstation && workstationCallbacks != null) {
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
    return snapshot.orElse(null);
  }

  private boolean economySnapshotVisible() {
    return !STOCK_ONLY_PRODUCT_SCOPE
        || navigation.current() == WorkspaceId.COMPANY_RESEARCH
        || navigation.current() == WorkspaceId.DIAGNOSTICS;
  }

  private void refreshEconomySnapshot(boolean force) {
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

  @Override
  public Map<String, MemoryAPI> getMemoryMap() {
    return Collections.emptyMap();
  }

  private void render() {
    if (dialog == null) {
      return;
    }
    refreshEconomySnapshot(false);
    TextPanelAPI text = nativeWorkstation ? null : dialog.getTextPanel();
    if (text != null) {
      text.clear();
      text.addPara(localization.text(TerminalLocalization.KEY_TITLE, "Sector Bourse"));
      text.addPara(
          localization.text(TerminalLocalization.KEY_BANNER, "Live trading terminal."),
          Color.LIGHT_GRAY);
      text.addPara(
          label("sxb.ui.workspace.current", "Workspace")
              + ": "
              + workspaceLabel(navigation.current()),
          Color.CYAN);
      renderPersistenceStatus(text);
    }

    CommittedSnapshotV1 previousRuntime = runtimeSnapshot.orElse(null);
    // 先刷新已提交运行时事实，再重建选项，确保展示的代际、订单版本和市场 tick 与玩家可选择的命令一致。
    runtimeSnapshot = renderRuntimeSession(text);
    logRuntimeDataChange(previousRuntime, runtimeSnapshot.orElse(null));
    refreshCommodityBook(false);
    if (text != null && !displaySnapshot().isPresent() && isProductQuoteVisible()) {
      if (isCommodityWorkspaceActive()) {
        renderCommodityDirectoryText(text);
      }
      if (isCommodityDetailActive()) {
        renderCommodityQuoteText(text);
      }
    }
    if (text != null && navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
      renderDividendText(text);
    }
    if (text != null) {
      renderFeedback(text);
    }
    if (text != null && navigation.current() == WorkspaceId.DIAGNOSTICS) {
      if (!snapshot.isPresent()) {
        text.addPara(
            localization.text(
                TerminalLocalization.KEY_UNAVAILABLE,
                "The game economy could not be read. No data was changed."),
            Color.ORANGE);
      } else {
        renderSnapshot(text, snapshot.get());
      }
    }
    if (nativeWorkstation) {
      configureWorkstationEscapeOption();
      if (!workstationRebuildPending) {
        rebuildWorkstation();
      }
    } else {
      configureOptions(runtimeSnapshot);
    }
  }

  /** 仅本地 UI 状态变化时重排原生区域，不重复读取运行时和游戏经济快照。 */
  private void renderLocal() {
    if (dialog == null || workstationClosing) {
      return;
    }
    if (nativeWorkstation) {
      configureWorkstationEscapeOption();
      if (!workstationRebuildPending) {
        rebuildWorkstation();
      }
    } else {
      configureOptions(runtimeSnapshot);
    }
  }

  private void configureWorkstationEscapeOption() {
    OptionPanelAPI options = dialog.getOptionPanel();
    options.clearOptions();
    if (nativeWorkstation) {
      // 原生版工作台自绘关闭按钮与全局 Esc；不再向底层 OptionPanel 写任何可见选项。
      return;
    }
    String close = localization.text(TerminalLocalization.KEY_CLOSE, "Close");
    options.addOption(close, OPTION_CLOSE);
    dialog.setOptionOnEscape(close, OPTION_CLOSE);
  }

  private void rebuildWorkstation() {
    if (!nativeWorkstation || workstationRoot == null) {
      return;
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
    if (workstationWorkspace != null && workstationWorkspace != navigation.current()) {
      navigationSlideFromWorkspace = workstationWorkspace;
      navigationSlideStartNanos = System.nanoTime();
    }
    if (canReuseWorkstationShell(width, height)) {
      refreshWorkstationRegions();
      rebuildExitPlanOverlay(width, height);
      rebuildCompanyCatalogMigrationOverlay(width, height);
      rebuildNumericInputOverlay(width, height);
      applyEntryMainOpacity();
      return;
    }
    if (workstationContent != null) {
      workstationRoot.removeComponent(workstationContent);
    }
    quotePanelState = null;
    workstationContent = workstationRoot.createCustomPanel(width, height, new ContentPanelPlugin());
    workstationRoot.addComponent(workstationContent).inTL(0f, 0f);
    workstationChartVisible = false;
    workstationChartInstrumentId = null;
    clearWorkstationNavigationView();
    workstationHeaderNavigation = null;
    sectorBreadthTickerSnapshot = null;
    sectorBreadthTickerPages = Collections.emptyList();
    sectorBreadthTickerPage = 0;
    sectorBreadthTickerRotateNanos = 0L;
    lastWorkstationDataFingerprint = null;
    lastWorkstationDataSnapshot = null;
    lastWorkstationSnapshotPresent = false;

    workstationLayout =
        TradingWorkstationLayoutV1.resolve(
            width,
            height,
            navigation.current() == WorkspaceId.ACCOUNT,
            navigation.current() == WorkspaceId.INSTRUMENT
                && displaySettings.showParticipantAttribution(),
            shouldShowMarketWatch(navigation.current()),
            shouldShowInspector());
    workstationInspectorBounds = shouldShowInspector() ? workstationLayout.ticket() : null;
    workstationHeaderLayout =
        TradingWorkstationHeaderLayoutV1.resolve(
            workstationLayout.header().width(), workstationLayout.header().height());
    workstationWorkspace = navigation.current();
    workstationShowMarketWatch = shouldShowMarketWatch(navigation.current());
    workstationShowInspector = shouldShowInspector();
    createWorkstationRegions();
    TradingWorkstationLayoutV1.Bounds market = workstationLayout.marketWatch();
    TradingWorkstationLayoutV1.Bounds quote = workstationLayout.quote();
    TradingWorkstationLayoutV1.Bounds chart = workstationLayout.chart();

    beginWorkstationRegion(WorkstationRegionId.HEADER);
    buildWorkstationHeader(width);
    if (workstationShowMarketWatch) {
      beginWorkstationRegion(WorkstationRegionId.MARKET);
      if (navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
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
    marketRegionRebuildRequested = false;
    beginWorkstationRegion(WorkstationRegionId.QUOTE);
    buildWorkstationQuoteRegion(quote.x(), quote.y(), quote.width(), quote.height());
    if (navigation.current() == WorkspaceId.INSTRUMENT) {
      beginWorkstationRegion(WorkstationRegionId.CHART);
      try {
        buildWorkstationPriceChart(chart.x(), chart.y(), chart.width(), chart.height());
      } catch (RuntimeException | LinkageError failure) {
        SectorBourseDiagnosticLog.warnWithReason(
            LOG, "SXB-UI-CHART-REGION", "price chart build", failure);
        logUiWarning("price chart region failed; using an empty chart state", failure);
        renderChartRegionFailure(chart);
      }
    } else if (navigation.current() == WorkspaceId.MARKETS) {
      beginWorkstationRegion(WorkstationRegionId.CHART);
      buildMarketScreenerView(chart.width(), chart.height());
    } else {
      beginWorkstationRegion(WorkstationRegionId.CHART);
      buildSecondaryWorkspaceContent(
          navigation.current(), chart.x(), chart.width(), chart.height());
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
    rebuildExitPlanOverlay(width, height);
    rebuildCompanyCatalogMigrationOverlay(width, height);
    rebuildNumericInputOverlay(width, height);
    lastWorkstationDataFingerprint = workstationDataFingerprint();
    lastWorkstationDataSnapshot = displaySnapshot().orElse(null);
    lastWorkstationSnapshotPresent = displaySnapshot().isPresent();
    uiRenderFailureLogged = false;
    applyEntryMainOpacity();
    if (!nativeWorkstationReported) {
      nativeWorkstationReported = true;
      logUiDetailed("nativeWorkstationInitialized=" + width + "x" + height);
    }
  }

  private void renderChartRegionFailure(TradingWorkstationLayoutV1.Bounds chart) {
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
        label("sxb.ui.chart.unavailable", "Chart data is unavailable."));
  }

  /** 内容容器只承载子面板，避免根面板和内容层重复触发同一主插件的生命周期。 */
  private static final class ContentPanelPlugin extends BaseCustomUIPanelPlugin {
    // 根面板负责渲染和输入；内容容器只承载子面板，不重复接管生命周期。
  }

  /** 在当前工作台内绘制独立的止盈/止损计划弹窗。 */
  private void rebuildExitPlanOverlay(float rootWidth, float rootHeight) {
    exitPlanUiRoot = null;
    exitPlanPanelView = null;
    if (exitPlanModalHost != null) {
      workstationRoot.removeComponent(exitPlanModalHost);
      exitPlanModalHost = null;
    }
    if (!exitPlanModalOpen || workstationRoot == null) {
      return;
    }
    int panelWidth = TradingOverlayPanelV1.exitPlanWidthFor(rootWidth);
    int panelHeight = TradingOverlayPanelV1.exitPlanHeightFor(rootHeight);
    float panelX = (rootWidth - panelWidth) * 0.5f;
    float panelY = (rootHeight - panelHeight) * 0.5f;
    TradingOverlayPanelV1 overlay =
        new TradingOverlayPanelV1(panelWidth, panelHeight, exitPlanFormContent(), 10, 6);
    exitPlanPanelView = overlay;
    UiRoot root = new UiRoot(new TradingModalScrimV1());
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
  private void rebuildCompanyCatalogMigrationOverlay(float rootWidth, float rootHeight) {
    companyCatalogMigrationUiRoot = null;
    if (companyCatalogMigrationModalHost != null) {
      if (workstationRoot != null) {
        workstationRoot.removeComponent(companyCatalogMigrationModalHost);
      }
      companyCatalogMigrationModalHost = null;
    }
    if (!companyCatalogMigrationModalOpen || workstationRoot == null) {
      return;
    }
    int panelWidth = TradingOverlayPanelV1.modalWidthFor(rootWidth);
    int panelHeight = TradingOverlayPanelV1.compactModalHeightFor(rootHeight);
    float panelX = (rootWidth - panelWidth) * 0.5f;
    float panelY = (rootHeight - panelHeight) * 0.5f;
    TradingOverlayPanelV1 overlay =
        new TradingOverlayPanelV1(
            panelWidth, panelHeight, companyCatalogMigrationFormContent(), 10, 6);
    UiRoot root = new UiRoot(new TradingModalScrimV1());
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

  private TradingFormContentV1 companyCatalogMigrationFormContent() {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            label("sxb.ui.company_migration.title", "公司身份迁移")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            label("sxb.ui.company_migration.subtitle", "核对后才会写入新存档代次；现金、持仓、订单和历史目标身份按同一映射保留。")));
    if (companyCatalogMigrationResult != null) {
      addCompanyCatalogMigrationResultBlocks(blocks, companyCatalogMigrationResult);
    } else {
      addCompanyCatalogMigrationPreviewBlocks(
          blocks,
          companyCatalogMigrationPreview == null
              ? unavailableCompanyCatalogMigrationPreviewView()
              : companyCatalogMigrationPreview);
    }
    blocks.add(companyCatalogMigrationActions());
    return new TradingFormContentV1(blocks);
  }

  private void addCompanyCatalogMigrationPreviewBlocks(
      List<TradingFormContentV1.BlockV1> blocks, CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    TradingFormContentV1.ToneV1 tone =
        preview.state() == CompanyCatalogMigrationUiPort.StateV1.READY
            ? TradingFormContentV1.ToneV1.ACCENT
            : preview.state() == CompanyCatalogMigrationUiPort.StateV1.NONE
                ? TradingFormContentV1.ToneV1.INFO
                : TradingFormContentV1.ToneV1.WARNING;
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            tone,
            companyCatalogMigrationPreviewHeadline(preview)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            preview.state() == CompanyCatalogMigrationUiPort.StateV1.BLOCKED
                ? TradingFormContentV1.ToneV1.WARNING
                : TradingFormContentV1.ToneV1.TEXT,
            companyCatalogMigrationPreviewDetail(preview)));
    if (preview.state() == CompanyCatalogMigrationUiPort.StateV1.READY
        || preview.state() == CompanyCatalogMigrationUiPort.StateV1.BLOCKED) {
      addCompanyCatalogMigrationCountBlocks(blocks, preview);
    }
  }

  private void addCompanyCatalogMigrationCountBlocks(
      List<TradingFormContentV1.BlockV1> blocks, CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            label("sxb.ui.company_migration.count_to_migrate", "待迁移公司")
                + " "
                + preview.mappedCompanies()
                + "    "
                + label("sxb.ui.company_migration.count_already", "已可移植")
                + " "
                + preview.alreadyCatalogBackedCompanies()
                + "    "
                + label("sxb.ui.company_migration.count_independent", "独立市场不变")
                + " "
                + preview.independentMarketCompanies()
                + "    "
                + label("sxb.ui.company_migration.count_missing", "缺少目录条目")
                + " "
                + preview.missingCatalogEntries()));
    if (!preview.mappedTargets().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              label("sxb.ui.company_migration.targets", "目标公司")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.TEXT,
              companyCatalogMigrationTargetSummary(preview)));
    }
  }

  private void addCompanyCatalogMigrationResultBlocks(
      List<TradingFormContentV1.BlockV1> blocks, CompanyCatalogMigrationUiPort.ResultV1 result) {
    if (result.applied()) {
      boolean ready = result.runtimeReady();
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              ready ? TradingFormContentV1.ToneV1.POSITIVE : TradingFormContentV1.ToneV1.WARNING,
              label(
                  ready
                      ? "sxb.ui.company_migration.success_heading"
                      : "sxb.ui.company_migration.runtime_pending_heading",
                  ready ? "迁移已保存" : "迁移已保存，交易服务尚未恢复")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.TEXT,
              label(
                  ready
                      ? "sxb.ui.company_migration.success_detail"
                      : "sxb.ui.company_migration.runtime_pending_detail",
                  ready ? "新存档代次已确认；现金、持仓、订单与历史按同一映射保留。" : "新存档代次已确认；请重新打开终端或重新读档后再交易。")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              label("sxb.ui.company_migration.migrated_companies", "已迁移公司")
                  + " "
                  + result.migratedCompanies()
                  + "    "
                  + label("sxb.ui.company_migration.migrated_instruments", "已重键工具")
                  + " "
                  + result.migratedInstruments()));
      return;
    }
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.WARNING,
            label("sxb.ui.company_migration.failure_heading", "迁移未确认")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.WARNING,
            companyCatalogMigrationFailureText(result.failure())));
  }

  private TradingFormContentV1.RowBlockV1 companyCatalogMigrationActions() {
    List<TradingFormContentV1.CellV1> cells = new ArrayList<TradingFormContentV1.CellV1>();
    if (companyCatalogMigrationResult != null) {
      if (companyCatalogMigrationResult.applied() && companyCatalogMigrationResult.runtimeReady()) {
        cells.add(
            companyCatalogMigrationButtonCell(
                "company-migration-continue",
                label("sxb.ui.company_migration.continue", "继续"),
                true,
                true,
                TradingFormContentV1.ToneV1.ACCENT,
                OPTION_COMPANY_MIGRATION_CLOSE));
      } else {
        cells.add(
            companyCatalogMigrationButtonCell(
                "company-migration-refresh",
                label("sxb.ui.company_migration.refresh", "重新检查"),
                true,
                false,
                TradingFormContentV1.ToneV1.INFO,
                OPTION_COMPANY_MIGRATION_REFRESH));
        cells.add(
            companyCatalogMigrationButtonCell(
                "company-migration-close",
                label("sxb.ui.company_migration.close", "关闭"),
                true,
                false,
                TradingFormContentV1.ToneV1.TEXT,
                OPTION_COMPANY_MIGRATION_CLOSE));
      }
      return TradingFormContentV1.row(
          30, 4, cells.toArray(new TradingFormContentV1.CellV1[cells.size()]));
    }
    CompanyCatalogMigrationUiPort.PreviewV1 preview =
        companyCatalogMigrationPreview == null
            ? unavailableCompanyCatalogMigrationPreviewView()
            : companyCatalogMigrationPreview;
    boolean ready = preview.state() == CompanyCatalogMigrationUiPort.StateV1.READY;
    cells.add(
        companyCatalogMigrationButtonCell(
            "company-migration-confirm",
            label("sxb.ui.company_migration.confirm", "确认迁移"),
            ready,
            ready,
            ready ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
            OPTION_COMPANY_MIGRATION_CONFIRM));
    if (!ready) {
      cells.add(
          companyCatalogMigrationButtonCell(
              "company-migration-refresh",
              label("sxb.ui.company_migration.refresh", "重新检查"),
              true,
              false,
              TradingFormContentV1.ToneV1.INFO,
              OPTION_COMPANY_MIGRATION_REFRESH));
    }
    cells.add(
        companyCatalogMigrationButtonCell(
            "company-migration-cancel",
            label(
                ready ? "sxb.ui.company_migration.cancel" : "sxb.ui.company_migration.close",
                ready ? "稍后处理" : "关闭"),
            true,
            false,
            TradingFormContentV1.ToneV1.TEXT,
            OPTION_COMPANY_MIGRATION_CLOSE));
    return TradingFormContentV1.row(
        30, 4, cells.toArray(new TradingFormContentV1.CellV1[cells.size()]));
  }

  private TradingFormContentV1.CellV1 companyCatalogMigrationButtonCell(
      String id,
      String text,
      boolean enabled,
      boolean selected,
      TradingFormContentV1.ToneV1 tone,
      String optionId) {
    return TradingFormContentV1.buttonCell(
        new TradingFormContentV1.ActionV1(
            id, text, enabled, selected, tone, () -> buttonPressed(optionId)),
        1f,
        120);
  }

  private String companyCatalogMigrationTargetSummary(
      CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    StringBuilder summary = new StringBuilder();
    String locale = localization.requestedLocale();
    for (CompanyCatalogMigrationUiPort.TargetCompanyV1 target : preview.mappedTargets()) {
      if (summary.length() > 0) {
        summary.append(" · ");
      }
      summary.append(target.displayName(locale)).append(" (").append(target.ticker()).append(")");
    }
    int remaining = preview.mappedCompanies() - preview.mappedTargets().size();
    if (remaining > 0) {
      if (summary.length() > 0) {
        summary.append(" · ");
      }
      summary.append(label("sxb.ui.company_migration.more", "另有")).append(" ").append(remaining);
    }
    return summary.toString();
  }

  private String companyCatalogMigrationPreviewHeadline(
      CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    switch (preview.state()) {
      case READY:
        return label("sxb.ui.company_migration.ready_heading", "可确认迁移");
      case BLOCKED:
        switch (preview.blockReason()) {
          case CATALOG_ENTRY_MISSING:
            return label("sxb.ui.company_migration.missing_heading", "公司目录缺少条目");
          case SEALED_ARCHIVE:
            return label("sxb.ui.company_migration.sealed_heading", "已封存历史阻断迁移");
          case UNSUPPORTED_SOURCE:
          default:
            return label("sxb.ui.company_migration.unsupported_heading", "旧档版本不受支持");
        }
      case UNAVAILABLE:
        return label("sxb.ui.company_migration.unavailable_heading", "迁移预览暂不可用");
      case NONE:
      default:
        return label("sxb.ui.company_migration.none_heading", "无需人工迁移");
    }
  }

  private String companyCatalogMigrationPreviewDetail(
      CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    switch (preview.state()) {
      case READY:
        return label("sxb.ui.company_migration.ready_detail", "旧公司身份可映射到可移植目录身份；确认前交易与保存保持不可用。");
      case BLOCKED:
        switch (preview.blockReason()) {
          case CATALOG_ENTRY_MISSING:
            return label(
                "sxb.ui.company_migration.missing_detail", "未执行迁移。请启用所需 Mod 或恢复公司目录后重新检查。");
          case SEALED_ARCHIVE:
            return label(
                "sxb.ui.company_migration.sealed_detail",
                "该存档已写入 sealed MARKET v5 且仍含旧身份；缺少可重建历史证据时不允许改写。");
          case UNSUPPORTED_SOURCE:
          default:
            return label("sxb.ui.company_migration.unsupported_detail", "当前来源版本不在可迁移范围内，未执行任何写入。");
        }
      case UNAVAILABLE:
        return label(
            "sxb.ui.company_migration.unavailable_detail", "无法读取当前存档的迁移预览；没有修改存档。请查看诊断日志后重新检查。");
      case NONE:
      default:
        return label("sxb.ui.company_migration.none_detail", "当前存档没有需要人工确认的旧公司身份。");
    }
  }

  private String companyCatalogMigrationFailureText(
      CompanyCatalogMigrationUiPort.FailureV1 failure) {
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

  private static CompanyCatalogMigrationUiPort.PreviewV1
      unavailableCompanyCatalogMigrationPreviewView() {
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

  private TradingFormContentV1 exitPlanFormContent() {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            label("sxb.ui.exit_plan.title", "仓位止盈 / 止损计划")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            label("sxb.ui.exit_plan.subtitle", "计划只在触发后提交退出订单；不会提前卖出持仓。")));
    ExitPlanMode[] modes = {
      ExitPlanMode.TAKE_PROFIT, ExitPlanMode.STOP_LOSS, ExitPlanMode.TRAILING_STOP
    };
    List<TradingFormContentV1.CellV1> modeCells = new ArrayList<TradingFormContentV1.CellV1>();
    for (ExitPlanMode mode : modes) {
      boolean active = mode == exitPlanMode;
      modeCells.add(
          TradingFormContentV1.buttonCell(
              new TradingFormContentV1.ActionV1(
                  "exit-plan-mode-" + mode.name(),
                  exitPlanModeText(mode),
                  true,
                  active,
                  active ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
                  () -> buttonPressed(OPTION_EXIT_PLAN_MODE_PREFIX + mode.name())),
              1f,
              72));
    }
    blocks.add(
        TradingFormContentV1.row(32, 4, modeCells.toArray(new TradingFormContentV1.CellV1[0])));

    boolean basisEnabled = exitPlanMode != ExitPlanMode.TRAILING_STOP;
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    label("sxb.ui.exit_plan.trigger_basis", "触发方式"),
                    0.72f,
                    62,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LONG_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-basis-percent",
                    label("sxb.ui.exit_plan.basis.percent", "盈亏 %"),
                    basisEnabled,
                    exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT,
                    exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.TEXT,
                    () ->
                        buttonPressed(
                            OPTION_EXIT_PLAN_BASIS_PREFIX
                                + ExitPlanTriggerBasis.RETURN_PERCENT.name())),
                1f,
                76),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-basis-price",
                    label("sxb.ui.exit_plan.basis.price", "绝对价格"),
                    true,
                    exitPlanTriggerBasis == ExitPlanTriggerBasis.ABSOLUTE_PRICE,
                    exitPlanTriggerBasis == ExitPlanTriggerBasis.ABSOLUTE_PRICE
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.TEXT,
                    () ->
                        buttonPressed(
                            OPTION_EXIT_PLAN_BASIS_PREFIX
                                + ExitPlanTriggerBasis.ABSOLUTE_PRICE.name())),
                1f,
                76)));
    boolean percentBasis = exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT;
    String exitPlanValueBeforeEdit = percentBasis ? exitPlanPercentDraft : exitPlanPriceDraft;
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    percentBasis
                        ? label("sxb.ui.exit_plan.return_percent", "盈亏 %")
                        : label("sxb.ui.exit_plan.trigger", "触发价"),
                    0.72f,
                    62,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LONG_LABEL_WIDTH),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    percentBasis ? "exit-plan-percent-input" : "exit-plan-price-input",
                    exitPlanValueBeforeEdit,
                    percentBasis ? "10" : "0.00",
                    TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                    true,
                    new TradingFormContentV1.TextInputListenerV1() {
                      @Override
                      public void changed(String value) {
                        if (percentBasis) {
                          exitPlanPercentDraft = value == null ? "" : value;
                        } else {
                          exitPlanPriceDraft = value == null ? "" : value;
                        }
                        exitPlanError = null;
                      }

                      @Override
                      public void submitted(String value) {
                        commitExitPlanInlineDraft(percentBasis, value, exitPlanValueBeforeEdit);
                      }

                      @Override
                      public void cancelled() {
                        cancelInlineDraft(
                            () -> {
                              if (percentBasis) {
                                exitPlanPercentDraft = exitPlanValueBeforeEdit;
                              } else {
                                exitPlanPriceDraft = exitPlanValueBeforeEdit;
                              }
                              exitPlanError = null;
                            });
                      }
                    },
                    StarsectorUiClipboardV1.INSTANCE),
                2.2f,
                100)));

    if (exitPlanMode == ExitPlanMode.TRAILING_STOP) {
      int[] presets = {200, 500, 1000};
      List<TradingFormContentV1.CellV1> presetCells = new ArrayList<TradingFormContentV1.CellV1>();
      presetCells.add(
          TradingFormContentV1.textCell(
                  TradingFormContentV1.TextRoleV1.CAPTION,
                  TradingFormContentV1.ToneV1.MUTED,
                  label("sxb.ui.exit_plan.distance", "距现价"),
                  0.72f,
                  62,
                  UiTextAlignment.LEFT)
              .withFixedWidth(TradingWorkstationMetricsV1.FORM_LONG_LABEL_WIDTH));
      for (int bps : presets) {
        boolean active = exitPlanTrailingDistanceBps == bps;
        presetCells.add(
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-distance-" + bps,
                    (bps / 100) + "%",
                    true,
                    active,
                    active ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
                    () -> buttonPressed(OPTION_EXIT_PLAN_DISTANCE_PREFIX + bps)),
                1f,
                48));
      }
      blocks.add(
          TradingFormContentV1.row(28, 5, presetCells.toArray(new TradingFormContentV1.CellV1[0])));
    } else {
      blocks.add(
          TradingFormContentV1.row(
              30,
              5,
              TradingFormContentV1.textCell(
                      TradingFormContentV1.TextRoleV1.CAPTION,
                      TradingFormContentV1.ToneV1.MUTED,
                      label("sxb.ui.exit_plan.presets", "常用比例"),
                      0.72f,
                      62,
                      UiTextAlignment.LEFT)
                  .withFixedWidth(TradingWorkstationMetricsV1.FORM_LONG_LABEL_WIDTH),
              TradingFormContentV1.sliderCell(
                  new TradingFormContentV1.SliderSpecV1(
                      "exit-plan-percent-slider",
                      100,
                      20_000,
                      1,
                      currentExitPlanSliderBps(),
                      TradingSliderV1.evenMarkers(100, 20_000, 8),
                      TradingFormContentV1.ToneV1.ACCENT,
                      true,
                      (value, committed) -> {
                        setExitPlanPercentBps(value);
                        if (exitPlanPanelView != null
                            && exitPlanPanelView.form().hasTextField("exit-plan-percent-input")) {
                          exitPlanPanelView
                              .form()
                              .textField("exit-plan-percent-input")
                              .setText(exitPlanPercentDraft);
                        }
                        if (committed) {
                          renderLocal();
                        }
                      }),
                  2.2f,
                  100)));
    }

    blocks.add(
        TradingFormContentV1.row(
            28,
            5,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                label("sxb.ui.exit_plan.quantity", "退出比例"),
                0.72f,
                62,
                UiTextAlignment.LEFT),
            TradingFormContentV1.sliderCell(
                new TradingFormContentV1.SliderSpecV1(
                    "exit-plan-ratio-slider",
                    POSITION_CLOSE_MIN_PERCENT,
                    POSITION_CLOSE_MAX_PERCENT,
                    1,
                    exitPlanQuantityPercentage,
                    TradingSliderV1.evenMarkers(
                        POSITION_CLOSE_MIN_PERCENT, POSITION_CLOSE_MAX_PERCENT, 4),
                    TradingFormContentV1.ToneV1.ACCENT,
                    true,
                    (value, committed) -> {
                      exitPlanQuantityPercentage = value;
                      updateExitPlanQuantityLabel();
                      if (committed) {
                        renderLocal();
                      }
                    }),
                2.2f,
                80)));
    blocks.add(
        TradingFormContentV1.text(
            "exit-plan-quantity",
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.ACCENT,
            exitPlanQuantityText(),
            UiTextAlignment.LEFT));
    blocks.add(
        TradingFormContentV1.row(
            28,
            4,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                label("sxb.ui.orders.time_in_force", "有效期"),
                0.72f,
                62,
                UiTextAlignment.LEFT),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-tif-day",
                    label("sxb.ui.ticket.tif.day", "DAY"),
                    true,
                    orderTimeInForce == TimeInForce.DAY,
                    orderTimeInForce == TimeInForce.DAY
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.TEXT,
                    () -> buttonPressed(OPTION_EXIT_PLAN_TIF_DAY)),
                1f,
                56),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-tif-gtc",
                    label("sxb.ui.ticket.tif.gtc", "GTC"),
                    true,
                    orderTimeInForce == TimeInForce.GTC,
                    orderTimeInForce == TimeInForce.GTC
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.TEXT,
                    () -> buttonPressed(OPTION_EXIT_PLAN_TIF_GTC)),
                1f,
                56)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            exitPlanDescription()));
    blocks.add(
        TradingFormContentV1.row(
            30,
            0,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-oco-disabled",
                    label("sxb.ui.exit_plan.oco_unavailable", "止盈 + 止损 OCO：等待原子双订单接口"),
                    false,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed("sxb.exit.plan.oco.disabled")),
                1f,
                120)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            label(
                "sxb.ui.exit_plan.oco_reason",
                "OCO 需要两条退出腿共享一次性持仓预占并原子提交；当前 ABI 尚未提供该入口，因此不会用两次普通提交伪造保护。")));
    if (exitPlanError != null && !exitPlanError.isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.NEGATIVE,
              exitPlanError));
    }
    blocks.add(
        TradingFormContentV1.row(
            32,
            5,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-cancel",
                    label("sxb.ui.command.cancel", "取消"),
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(OPTION_EXIT_PLAN_CANCEL)),
                1f,
                80),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-apply",
                    label("sxb.ui.exit_plan.apply", "创建自动退出计划"),
                    true,
                    true,
                    TradingFormContentV1.ToneV1.ACCENT,
                    () -> buttonPressed(OPTION_EXIT_PLAN_APPLY)),
                1.4f,
                120)));
    return new TradingFormContentV1(blocks);
  }

  private String exitPlanModeText(ExitPlanMode mode) {
    switch (mode) {
      case TAKE_PROFIT:
        return label("sxb.ui.exit_plan.mode.take_profit", "固定止盈");
      case STOP_LOSS:
        return label("sxb.ui.exit_plan.mode.stop_loss", "固定止损");
      case TRAILING_STOP:
        return label("sxb.ui.exit_plan.mode.trailing", "移动止损");
      default:
        throw new AssertionError("unreachable exit plan mode");
    }
  }

  private int currentExitPlanSliderBps() {
    try {
      return Math.max(
          100, Math.min(20_000, PLAYER_NUMERIC_INPUT.parsePercentBps(exitPlanPercentDraft)));
    } catch (IllegalArgumentException failure) {
      return 100;
    }
  }

  private String exitPlanQuantityText() {
    long quantity =
        closeQuantity(sellableQuantity(runtimeSnapshot).orElse(0L), exitPlanQuantityPercentage, 1L);
    return exitPlanQuantityPercentage
        + "% / "
        + quantity
        + " "
        + label("sxb.ui.position.shares", "股");
  }

  private void updateExitPlanQuantityLabel() {
    if (exitPlanPanelView == null || !exitPlanPanelView.hasText("exit-plan-quantity")) {
      return;
    }
    exitPlanPanelView.text("exit-plan-quantity").setText(exitPlanQuantityText());
  }

  private String exitPlanDescription() {
    if (exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT
        && exitPlanMode != ExitPlanMode.TRAILING_STOP) {
      String signedPercent =
          exitPlanMode == ExitPlanMode.TAKE_PROFIT
              ? "+" + exitPlanPercentDraft + "%"
              : "-" + exitPlanPercentDraft + "%";
      return String.format(
          Locale.ROOT,
          label("sxb.ui.exit_plan.percent_help", "保证金收益达到 %s（有效杠杆 %sx）时触发；预计触发价为 %s。"),
          signedPercent,
          selectedEffectiveLeverage().setScale(2, RoundingMode.HALF_UP).toPlainString(),
          exitPlanPriceDraft.isEmpty() ? "-" : exitPlanPriceDraft);
    }
    switch (exitPlanMode) {
      case TAKE_PROFIT:
        return label("sxb.ui.exit_plan.take_profit_help", "标记价达到触发价后，按所选比例提交受保护卖出。");
      case STOP_LOSS:
        return label("sxb.ui.exit_plan.stop_loss_help", "标记价跌到触发价后，按所选比例提交受保护卖出。");
      case TRAILING_STOP:
        return String.format(
            Locale.ROOT,
            label("sxb.ui.exit_plan.trailing_help", "达到激活价后跟踪有利价格；回撤 %s%% 触发卖出。"),
            exitPlanTrailingDistanceBps / 100d);
      default:
        throw new AssertionError("unreachable exit plan mode");
    }
  }

  /** 在当前工作台内重建共享 retained 数值输入 Modal，旧原生输入和按钮路径不再参与。 */
  private void rebuildNumericInputOverlay(float rootWidth, float rootHeight) {
    numericInputUiRoot = null;
    numericInputView = null;
    if (numericInputModalHost != null) {
      workstationRoot.removeComponent(numericInputModalHost);
      numericInputModalHost = null;
    }
    if (numericInputTarget == null || workstationRoot == null) {
      return;
    }
    int panelWidth = NumericInputModalV1.panelWidthFor(rootWidth);
    int panelHeight = NumericInputModalV1.panelHeightFor(rootHeight);
    NumericInputModalV1.Content content =
        new NumericInputModalV1.Content(
            numericInputTitle(),
            numericInputDraft,
            numericInputMode(),
            numericInputError == null ? numericInputPrompt() : numericInputError,
            label("sxb.ui.input.keyboard_hint", "Type to replace · Enter confirm · Esc cancel"),
            label("sxb.ui.command.clear", "CLEAR"),
            label("sxb.ui.command.cancel", "CANCEL"),
            label("sxb.ui.command.submit", "CONFIRM"),
            this::numericInputTextChanged,
            ignored -> confirmNumericInput(),
            this::cancelNumericInput);
    numericInputView =
        new NumericInputModalV1(panelWidth, panelHeight, content, StarsectorUiClipboardV1.INSTANCE);
    UiRoot root = new UiRoot(new TradingModalScrimV1());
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
  private void refreshNumericInputOverlay() {
    if (numericInputView == null) {
      return;
    }
    if (!Objects.equals(numericInputDraft, numericInputView.text())) {
      numericInputView.setText(numericInputDraft);
    }
    numericInputView.setError(numericInputError);
  }

  private boolean canReuseWorkstationShell(float width, float height) {
    if (workstationContent == null
        || workstationRegions.isEmpty()
        || workstationWorkspace != navigation.current()
        || workstationShowMarketWatch != shouldShowMarketWatch(navigation.current())
        || workstationShowInspector != shouldShowInspector()
        || workstationLayout == null) {
      return false;
    }
    return Math.abs(workstationLayout.header().width() - width) < 1f
        && Math.abs(workstationLayout.header().height() - height) < 1f;
  }

  private boolean shouldShowInspector() {
    return workstationInspectorOpen;
  }

  private void openCompactInspector() {
    if (!workstationInspectorOpen) {
      workstationInspectorOpen = true;
      workstationRebuildPending = nativeWorkstation;
    }
  }

  /** 左栏在市场、交易和公司研究页承载当前工作区需要的上下文列表。 */
  private static boolean shouldShowMarketWatch(WorkspaceId workspace) {
    return workspace == WorkspaceId.MARKETS
        || workspace == WorkspaceId.INSTRUMENT
        || workspace == WorkspaceId.COMPANY_RESEARCH;
  }

  /** 非交易工作区使用各自的摘要、主内容、专用侧栏和活动区，不复用交易票据栈。 */
  private static boolean isSecondaryWorkspace(WorkspaceId workspace) {
    return workspace == WorkspaceId.ORDERS
        || workspace == WorkspaceId.ACCOUNT
        || workspace == WorkspaceId.COMPANY_RESEARCH
        || workspace == WorkspaceId.DIAGNOSTICS;
  }

  private void refreshWorkstationRegions() {
    workstationChartVisible = false;
    workstationChartInstrumentId = null;
    if (workstationShowMarketWatch
        && (marketRegionRebuildRequested || !updateWorkstationMarketRows())) {
      rebuildWorkstationRegion(WorkstationRegionId.MARKET);
      marketRegionRebuildRequested = false;
    }
    refreshWorkstationQuoteRegion();
    if (navigation.current() == WorkspaceId.INSTRUMENT) {
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
    } else if (navigation.current() == WorkspaceId.MARKETS
        || isSecondaryWorkspace(navigation.current())) {
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
    } else {
      beginWorkstationRegion(WorkstationRegionId.CHART);
    }
    rebuildWorkstationRegion(WorkstationRegionId.TICKET);
    activeWorkstationRegion = null;
  }

  private void createWorkstationRegions() {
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

  private void addWorkstationRegion(
      WorkstationRegionId id, float x, float y, float width, float height) {
    CustomPanelAPI panel =
        workstationContent.createCustomPanel(
            Math.max(1f, width), Math.max(1f, height), new WorkstationRegionPlugin(id, null, 0f));
    workstationContent.addComponent(panel).inTL(x, y);
    workstationRegions.put(id, new WorkstationRegion(id, panel, x, y, width));
  }

  private void beginWorkstationRegion(WorkstationRegionId id) {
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

  private void buildWorkstationHeader(float width) {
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
    workstationHeaderUiRoot = new UiRoot(workstationHeaderView);
    workstationNavigationView = workstationHeaderView.navigationView();
    if (navigationSlideFromWorkspace != null) {
      int previous = primaryWorkspaceIndex(navigationSlideFromWorkspace);
      int current = primaryWorkspaceIndex(navigation.current());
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

  private TradingWorkstationHeaderViewV1.Content workstationHeaderContent(
      TradingWorkstationHeaderViewV1.Navigation navigation) {
    String[] clock = campaignClockLines();
    TradingWorkstationHeaderViewV1.Navigation resolvedNavigation =
        navigation != null ? navigation : workstationHeaderNavigation();
    return new TradingWorkstationHeaderViewV1.Content(
        clock[0],
        clock[1],
        workstationAccountLine(),
        workstationTradingLine(),
        workstationCloseLabel(),
        this::closeWorkstation,
        resolvedNavigation);
  }

  private String workstationCloseLabel() {
    String close =
        localization.text(TerminalLocalization.KEY_CLOSE, "Close").toUpperCase(Locale.ROOT);
    return close + "  [ESC]";
  }

  /** 顶部资产摘要只保留玩家决策需要的账户指标。 */
  private String workstationAccountLine() {
    if (!displaySnapshot().isPresent()) {
      return label("sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable.");
    }
    CommittedSnapshotV1 current = displaySnapshot().get();
    CashTradingAccountReadViewV1 account = current.account();
    long netAssets = accountNetAssetsMinorUnits(current);
    long frozen = accountFrozenMinorUnits(account);
    return label("sxb.ui.account.net_assets", "NET ASSETS")
        + " "
        + (netAssets == Long.MIN_VALUE ? "-" : money(netAssets))
        + "   "
        + label("sxb.ui.runtime.cash_balance", "Cash balance")
        + " "
        + money(account.cashFree().minorUnits())
        + "   "
        + label("sxb.ui.runtime.frozen", "Frozen")
        + " "
        + (frozen == Long.MIN_VALUE ? "-" : money(frozen));
  }

  /** 净资产优先使用风险内核的净权益；旧快照没有风险证据时才退回现金加持仓。 */
  private static long accountNetAssetsMinorUnits(CommittedSnapshotV1 snapshot) {
    if (snapshot.riskResult().isPresent() && snapshot.riskResult().get().snapshot().isPresent()) {
      return snapshot.riskResult().get().snapshot().get().marginEquity().minorUnits();
    }
    try {
      return Math.addExact(
          snapshot.account().cash().minorUnits(), snapshot.positionValueMinorUnits());
    } catch (ArithmeticException overflow) {
      return Long.MIN_VALUE;
    }
  }

  /** 冻结资金由总现金减可用现金得到，涵盖订单预留、空头受限和结算准备金。 */
  private static long accountFrozenMinorUnits(CashTradingAccountReadViewV1 account) {
    try {
      long frozen =
          Math.subtractExact(account.cash().minorUnits(), account.cashFree().minorUnits());
      return frozen < 0L ? Long.MIN_VALUE : frozen;
    } catch (ArithmeticException overflow) {
      return Long.MIN_VALUE;
    }
  }

  /** 构造命令栏内嵌导航；工作区切换才重建，时钟和账户刷新只替换文本。 */
  private TradingWorkstationHeaderViewV1.Navigation workstationHeaderNavigation() {
    List<WorkspaceId> visible = new ArrayList<WorkspaceId>();
    visible.add(WorkspaceId.INSTRUMENT);
    visible.add(WorkspaceId.MARKETS);
    visible.add(WorkspaceId.ORDERS);
    visible.add(WorkspaceId.ACCOUNT);
    visible.add(WorkspaceId.COMPANY_RESEARCH);
    boolean diagnosticsVisible = displaySettings.canNavigateTo(WorkspaceId.DIAGNOSTICS);
    List<TradingNavigationViewV1.Item> primaryItems =
        new ArrayList<TradingNavigationViewV1.Item>(visible.size());
    for (WorkspaceId workspace : visible) {
      primaryItems.add(
          new TradingNavigationViewV1.Item(
              workspace.id(),
              workspaceNavigationLabel(workspace),
              true,
              workspace == navigation.current(),
              () -> buttonPressed(OPTION_WORKSPACE_PREFIX + workspace.id())));
    }
    TradingNavigationViewV1.Item diagnosticsItem =
        diagnosticsVisible
            ? new TradingNavigationViewV1.Item(
                WorkspaceId.DIAGNOSTICS.id(),
                workspaceNavigationLabel(WorkspaceId.DIAGNOSTICS),
                true,
                navigation.current() == WorkspaceId.DIAGNOSTICS,
                () -> buttonPressed(OPTION_WORKSPACE_PREFIX + WorkspaceId.DIAGNOSTICS.id()))
            : null;
    TradingNavigationViewV1.Item inspectorItem =
        new TradingNavigationViewV1.Item(
            "inspector",
            label("sxb.ui.inspector.toggle", "DETAILS")
                + (workstationShowInspector ? "  <" : "  >"),
            true,
            workstationShowInspector,
            () -> buttonPressed(OPTION_TOGGLE_INSPECTOR));
    TradingNavigationViewV1.Item pauseItem =
        new TradingNavigationViewV1.Item(
            "campaign_pause",
            campaignTimeControlLabel(),
            true,
            campaignTimePaused(),
            () -> buttonPressed(OPTION_TOGGLE_CAMPAIGN_PAUSE));
    sectorBreadthTickerSnapshot = displaySnapshot().orElse(null);
    sectorBreadthTickerPages =
        sectorBreadthTickerSnapshot == null
            ? Collections.<String>emptyList()
            : sectorBreadthTickerPages(sectorBreadthTickerSnapshot);
    sectorBreadthTickerPage = 0;
    sectorBreadthTickerRotateNanos = System.nanoTime() + 2_800_000_000L;
    return new TradingWorkstationHeaderViewV1.Navigation(
        primaryItems, diagnosticsItem, inspectorItem, pauseItem, sectorBreadthTickerText());
  }

  private void clearWorkstationNavigationView() {
    workstationNavigationView = null;
  }

  private static int primaryWorkspaceIndex(WorkspaceId workspace) {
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

  private List<SectorBreadthAccumulator> sectorBreadthRows(CommittedSnapshotV1 current) {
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

  private List<String> sectorBreadthTickerPages(CommittedSnapshotV1 snapshot) {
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

  private static String sectorBreadthItem(SectorBreadthAccumulator sector) {
    return sector.name
        + " "
        + (sector.hasChange()
            ? String.format(Locale.ROOT, "%+.2f%%", sector.average() * 100d)
            : "--");
  }

  private String sectorBreadthTickerText() {
    if (sectorBreadthTickerPages.isEmpty()) {
      return "";
    }
    int page = Math.min(sectorBreadthTickerPage, sectorBreadthTickerPages.size() - 1);
    return sectorBreadthTickerPages.get(page);
  }

  /** 行业轮播只替换一个 Label，不重建导航按钮或工作区。 */
  private void updateSectorBreadthTicker(long nowNanos) {
    if (workstationNavigationView == null) {
      return;
    }
    CommittedSnapshotV1 current = displaySnapshot().orElse(null);
    if (current != sectorBreadthTickerSnapshot) {
      sectorBreadthTickerSnapshot = current;
      sectorBreadthTickerPages =
          current == null ? Collections.<String>emptyList() : sectorBreadthTickerPages(current);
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
  private void buildWorkstationCompanyList(float x, float y, float width, float height) {
    buildRetainedCompanyRail();
  }

  /** 搜索、筛选、清空与动态行共用与预览相同的 retained 轨道，不再创建旧 Tooltip 控件。 */
  private void buildRetainedCompanyRail() {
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
    companyRailUiRoot = new UiRoot(companyRailView);
    syncCompanyRailFocusTargets();
    companyRailLayoutDirty = true;
  }

  private CompanyRailContentV1 buildCompanyRailContent(int viewHeight) {
    CompanyRailContentV1.SearchV1 search =
        new CompanyRailContentV1.SearchV1(
            "company-rail-search",
            companySearchState.query(),
            productLabel(
                "sxb.ui.company.search.placeholder",
                "Search company, industry, or faction",
                "搜索公司、行业或势力"),
            label("sxb.ui.company.search.apply", "FIND"),
            true,
            this::applyCompanyRailSearch,
            this::companyRailSearchChanged,
            this::companyRailSearchSubmitted,
            this::companyRailSearchCancelled);
    List<CompanyRailContentV1.ActionV1> filters = new ArrayList<CompanyRailContentV1.ActionV1>(3);
    filters.add(
        new CompanyRailContentV1.ActionV1(
            OPTION_COMPANY_FACTION_CYCLE,
            companyFactionFilterButtonText(),
            true,
            companyFactionFilterId != null,
            companyFactionFilterId == null
                ? CompanyRailContentV1.ToneV1.MUTED
                : CompanyRailContentV1.ToneV1.ACCENT,
            () -> buttonPressed(OPTION_COMPANY_FACTION_CYCLE)));
    filters.add(
        new CompanyRailContentV1.ActionV1(
            OPTION_COMPANY_INDUSTRY_CYCLE,
            companyIndustryFilterButtonText(),
            true,
            companyIndustryFilterId != null,
            companyIndustryFilterId == null
                ? CompanyRailContentV1.ToneV1.MUTED
                : CompanyRailContentV1.ToneV1.ACCENT,
            () -> buttonPressed(OPTION_COMPANY_INDUSTRY_CYCLE)));
    filters.add(
        new CompanyRailContentV1.ActionV1(
            OPTION_COMPANY_STATUS_CYCLE,
            companyStatusFilterButtonText(),
            true,
            companyStatusFilter != null,
            companyStatusFilter == null
                ? CompanyRailContentV1.ToneV1.MUTED
                : CompanyRailContentV1.ToneV1.ACCENT,
            () -> buttonPressed(OPTION_COMPANY_STATUS_CYCLE)));
    boolean filtersActive = companyFiltersActive();
    CompanyRailContentV1.ActionV1 clearAction =
        filtersActive
            ? new CompanyRailContentV1.ActionV1(
                "company-clear-filters",
                label("sxb.ui.market.filter.clear", "CLEAR"),
                true,
                false,
                CompanyRailContentV1.ToneV1.INFO,
                () -> buttonPressed(OPTION_COMPANY_CLEAR_FILTERS))
            : null;
    CompanyRailContentV1.BuilderV1 builder =
        CompanyRailContentV1.builder()
            .title(label("sxb.ui.company.list_title", "COMPANIES"))
            .columns(
                label("sxb.ui.workstation.name", "NAME"),
                label("sxb.ui.company.lifecycle_status", "STATUS"))
            .search(search)
            .filters(filters)
            .clearAction(clearAction);
    Optional<CommittedSnapshotV1> displayed = displaySnapshot();
    if (!displayed.isPresent()) {
      return builder
          .countText("0")
          .emptyMessage(
              label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."))
          .build();
    }
    CommittedSnapshotV1 current = displayed.get();
    ensureSelectedMarket(current);
    List<String> allKeys = companySelectionKeys(current);
    if (allKeys.isEmpty()) {
      return builder
          .countText("0")
          .emptyMessage(
              filtersActive
                  ? label(
                          "sxb.ui.company.filter.empty",
                          "No companies match the current search and filters.")
                      + " ["
                      + companyFilterSummary()
                      + "]"
                  : label("sxb.ui.company.list_empty", "No listed companies are available."))
          .build();
    }
    String activeKey =
        selectedCatalogCompanyId == null
            ? selectedInstrumentId == null
                ? ""
                : companyInstrumentSelectionKey(selectedInstrumentId)
            : companyCatalogSelectionKey(selectedCatalogCompanyId);
    if (!allKeys.contains(activeKey)) {
      selectCompanyListKey(allKeys.get(0));
    }
    int pageCapacity = CompanyRailViewV1.rowCapacity(viewHeight, filtersActive);
    int pageCount = marketPageCount(allKeys, pageCapacity);
    companyListPage = Math.max(0, Math.min(companyListPage, pageCount - 1));
    List<String> visibleKeys =
        new ArrayList<String>(
            TradingListWindowV1.page(allKeys, companyListPage, Math.max(1, pageCapacity)));
    CompanyRailContentV1.PagerV1 pager = null;
    if (pageCount > 1) {
      pager =
          new CompanyRailContentV1.PagerV1(
              (companyListPage + 1) + "/" + pageCount,
              companyListPage > 0,
              companyListPage + 1 < pageCount,
              () -> buttonPressed(OPTION_MARKET_PREVIOUS_PAGE),
              () -> buttonPressed(OPTION_MARKET_NEXT_PAGE));
    }
    List<CompanyRailContentV1.RowV1> rows =
        new ArrayList<CompanyRailContentV1.RowV1>(visibleKeys.size());
    for (String selectionKey : visibleKeys) {
      String name = companySelectionDisplayName(selectionKey);
      String status = companySelectionStatusText(selectionKey);
      if (name.isEmpty() || status.isEmpty()) {
        continue;
      }
      rows.add(
          new CompanyRailContentV1.RowV1(
              selectionKey,
              name,
              status,
              companySelectionStatusTone(selectionKey),
              companySelectionIsActive(
                  selectionKey, selectedInstrumentId, selectedCatalogCompanyId),
              companySelectionActivation(selectionKey)));
    }
    return builder
        .countText(Integer.toString(allKeys.size()))
        .pager(pager)
        .rows(rows)
        .emptyMessage(
            filtersActive
                ? label(
                        "sxb.ui.company.filter.empty",
                        "No companies match the current search and filters.")
                    + " ["
                    + companyFilterSummary()
                    + "]"
                : label("sxb.ui.company.list_empty", "No listed companies are available."))
        .build();
  }

  /** 搜索、筛选与翻页在同一个搜索框和 fixed row pool 上原地更新，不重建整个工作区。 */
  private boolean refreshCompanyRailContentInPlace() {
    if (companyRailUiRoot == null
        || companyRailView == null
        || navigation.current() != WorkspaceId.COMPANY_RESEARCH
        || workstationLayout == null) {
      return false;
    }
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    int viewHeight = Math.max(1, Math.round(marketBounds.height()));
    String beforeInstrument = selectedInstrumentId;
    String beforeCatalog = selectedCatalogCompanyId;
    if (!companyRailView.updateContent(buildCompanyRailContent(viewHeight))) {
      return false;
    }
    syncCompanyRailFocusTargets();
    companyRailLayoutDirty = true;
    if (!Objects.equals(beforeInstrument, selectedInstrumentId)
        || !Objects.equals(beforeCatalog, selectedCatalogCompanyId)) {
      refreshWorkstationQuoteRegion();
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
      rebuildWorkstationRegion(WorkstationRegionId.TICKET);
    }
    lastWorkstationDataFingerprint = workstationDataFingerprint();
    return true;
  }

  private void syncCompanyRailFocusTargets() {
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

  private String companySelectionDisplayName(String key) {
    if (key.startsWith("instrument:")) {
      return instrumentDisplayName(key.substring("instrument:".length()));
    }
    String companyId = key.substring("catalog:".length());
    return companyCatalog
        .findByCompanyId(companyId)
        .map(entry -> catalogCompanyDisplayName(entry, localization.requestedLocale()))
        .orElse("");
  }

  private Runnable companySelectionActivation(String key) {
    if (key.startsWith("instrument:")) {
      String instrumentId = key.substring("instrument:".length());
      return () -> buttonPressed(OPTION_SELECT_MARKET_PREFIX + instrumentId);
    }
    String companyId = key.substring("catalog:".length());
    return () -> buttonPressed(OPTION_SELECT_CATALOG_COMPANY_PREFIX + companyId);
  }

  private CompanyRailContentV1.ToneV1 companySelectionStatusTone(String key) {
    if (key.startsWith("instrument:")) {
      CompanyLifecycleStateV1 state =
          companyForInstrumentPresentation(key.substring("instrument:".length()));
      if (state == null) {
        return CompanyRailContentV1.ToneV1.MUTED;
      }
      switch (state.instrumentLifecycle()) {
        case ACTIVE:
          return CompanyRailContentV1.ToneV1.SUCCESS;
        case SUSPENDED:
          return CompanyRailContentV1.ToneV1.WARNING;
        case DELIST_PENDING:
          return CompanyRailContentV1.ToneV1.CRITICAL;
        case SETTLED:
        default:
          return CompanyRailContentV1.ToneV1.MUTED;
      }
    }
    String companyId = key.substring("catalog:".length());
    Optional<CompanyCatalogEntryV1> entry = companyCatalog.findByCompanyId(companyId);
    if (!entry.isPresent()) {
      return CompanyRailContentV1.ToneV1.MUTED;
    }
    String runtimeState = entry.get().runtimeState().toUpperCase(Locale.ROOT);
    if ("ELIGIBLE_UNLISTED".equals(runtimeState)) {
      return CompanyRailContentV1.ToneV1.INFO;
    }
    if ("LISTING_REVIEW".equals(runtimeState)
        || "LISTING_APPROVED".equals(runtimeState)
        || "PENDING_LISTING".equals(runtimeState)) {
      return CompanyRailContentV1.ToneV1.ACCENT;
    }
    return CompanyRailContentV1.ToneV1.MUTED;
  }

  /** 公司行在快照 tick 变化时原地更新名称与生命周期状态，不重建搜索框。 */
  private boolean updateWorkstationCompanyRows() {
    if (navigation.current() != WorkspaceId.COMPANY_RESEARCH
        || companyRailUiRoot == null
        || companyRailView == null
        || workstationLayout == null) {
      return false;
    }
    int viewHeight = Math.max(1, Math.round(workstationLayout.marketWatch().height()));
    if (!companyRailView.updateContent(buildCompanyRailContent(viewHeight))) {
      return false;
    }
    syncCompanyRailFocusTargets();
    companyRailLayoutDirty = true;
    return true;
  }

  private List<String> companyInstrumentIds(CommittedSnapshotV1 current) {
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

  private List<String> companySelectionKeys(CommittedSnapshotV1 current) {
    List<String> result = new ArrayList<String>();
    for (String instrumentId : companyInstrumentIds(current)) {
      result.add(companyInstrumentSelectionKey(instrumentId));
    }
    for (CompanyCatalogEntryV1 entry : companyCatalogCandidates(current)) {
      result.add(companyCatalogSelectionKey(entry.companyId()));
    }
    return result;
  }

  private List<CompanyCatalogEntryV1> companyCatalogCandidates(CommittedSnapshotV1 current) {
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

  private Optional<CompanyCatalogEntryV1> selectedCatalogCompanyEntry() {
    return selectedCatalogCompanyId == null
        ? Optional.<CompanyCatalogEntryV1>empty()
        : companyCatalog.findByCompanyId(selectedCatalogCompanyId);
  }

  private String catalogCompanyDisplayName(CompanyCatalogEntryV1 entry, String locale) {
    return companyDisplayNames.resolve(entry.companyId(), locale, entry.displayName(locale));
  }

  private static String companyInstrumentSelectionKey(String instrumentId) {
    return "instrument:" + instrumentId;
  }

  private static String companyCatalogSelectionKey(String companyId) {
    return "catalog:" + companyId;
  }

  private void selectCompanyListKey(String key) {
    if (key.startsWith("instrument:")) {
      selectInstrument(key.substring("instrument:".length()));
      return;
    }
    if (key.startsWith("catalog:")) {
      selectedCatalogCompanyId = key.substring("catalog:".length());
    }
  }

  private static boolean companySelectionIsActive(
      String key, String selectedInstrumentId, String selectedCatalogCompanyId) {
    if (key.startsWith("instrument:")) {
      return selectedCatalogCompanyId == null
          && key.substring("instrument:".length()).equals(selectedInstrumentId);
    }
    return key.substring("catalog:".length()).equals(selectedCatalogCompanyId);
  }

  private String companySelectionStatusText(String key) {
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

  private String companyLifecycleShortText(InstrumentLifecycle lifecycle) {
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
  private List<String> companyFactionFilterIds(CommittedSnapshotV1 snapshot) {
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
  private List<String> companyIndustryFilterIds(CommittedSnapshotV1 snapshot) {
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

  private void cycleCompanyFactionFilter() {
    if (!displaySnapshot().isPresent()) {
      return;
    }
    companyFactionFilterId =
        nextFilterValue(companyFactionFilterId, companyFactionFilterIds(displaySnapshot().get()));
    companyListPage = 0;
    if (refreshCompanyRailContentInPlace()) {
      return;
    }
    marketRegionRebuildRequested = true;
    renderLocal();
  }

  private void cycleCompanyIndustryFilter() {
    if (!displaySnapshot().isPresent()) {
      return;
    }
    companyIndustryFilterId =
        nextFilterValue(companyIndustryFilterId, companyIndustryFilterIds(displaySnapshot().get()));
    companyListPage = 0;
    if (refreshCompanyRailContentInPlace()) {
      return;
    }
    marketRegionRebuildRequested = true;
    renderLocal();
  }

  private void cycleCompanyStatusFilter() {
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
    if (refreshCompanyRailContentInPlace()) {
      return;
    }
    marketRegionRebuildRequested = true;
    renderLocal();
  }

  private String companyFactionFilterButtonText() {
    return productLabel("sxb.ui.market.filter.faction", "FAC", "势力")
        + (companyFactionFilterId == null ? "" : "*");
  }

  private String companyIndustryFilterButtonText() {
    return productLabel("sxb.ui.market.filter.industry", "IND", "行业")
        + (companyIndustryFilterId == null ? "" : "*");
  }

  private String companyStatusFilterButtonText() {
    return productLabel("sxb.ui.company.lifecycle_status", "STATUS", "状态")
        + (companyStatusFilter == null ? "" : "*");
  }

  private String companyFilterSummary() {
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

  private boolean companyFiltersActive() {
    return !companySearchState.query().trim().isEmpty()
        || companyFactionFilterId != null
        || companyIndustryFilterId != null
        || companyStatusFilter != null;
  }

  private void buildWorkstationMarketList(float x, float y, float width, float height) {
    if (!isAssetFilterVisible(assetFilter)) {
      assetFilter = AssetFilter.STOCKS;
    }
    if (assetFilter != AssetFilter.FUTURES) {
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
        label("sxb.ui.workstation.market_watch", "MARKET WATCH"),
        WORKSTATION_TEXT,
        true);

    float tabGap = 1f;
    int visibleFilterCount = 0;
    for (AssetFilter filter : AssetFilter.values()) {
      if (isAssetFilterVisible(filter)) {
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
      if (!isAssetFilterVisible(filter)) {
        continue;
      }
      addWorkstationButtonAt(
          tabX,
          y + 24f,
          tabWidth,
          18f,
          assetFilterText(filter),
          OPTION_ASSET_FILTER_PREFIX + filter.name(),
          assetFilter == filter ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
          assetFilter == filter ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
          true);
      tabX += tabWidth + tabGap;
    }
    boolean screensMarkets = navigation.current() == WorkspaceId.MARKETS;
    if (!screensMarkets && assetFilter != AssetFilter.FUTURES) {
      float controlsY = y + 45f;
      float controlGap = 3f;
      float availableWidth = WorkstationTextBudgetV1.availableWidth(width, 12f);
      String changeLabel = marketSortText(MarketSort.CHANGE);
      String marketCapLabel = marketSortText(MarketSort.MARKET_CAP);
      String factionLabel = productLabel("sxb.ui.market.filter.faction", "Faction", "势力");
      String periodLabel = marketPerformancePeriodText(marketPerformancePeriod) + " >";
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
        logUiWarning("market control row below minimum width", null);
      }
      for (int index = 0; index < labels.length; index++) {
        addWorkstationButtonAt(
            layout.position(index),
            controlsY,
            layout.width(index),
            23f,
            labels[index],
            index == 0
                ? OPTION_MARKET_SORT_CHANGE
                : index == 1
                    ? OPTION_MARKET_SORT_MARKET_CAP
                    : index == 2 ? OPTION_MARKET_GROUP_FACTION : OPTION_MARKET_PERIOD_CYCLE,
            index == 0 && marketSort == MarketSort.CHANGE
                    || index == 1 && marketSort == MarketSort.MARKET_CAP
                    || index == 2 && marketGroupByFaction
                    || index == 3
                ? WORKSTATION_ACCENT
                : WORKSTATION_MUTED,
            index == 0 && marketSort == MarketSort.CHANGE
                    || index == 1 && marketSort == MarketSort.MARKET_CAP
                    || index == 2 && marketGroupByFaction
                    || index == 3
                ? WORKSTATION_PANEL_ALT
                : WORKSTATION_PANEL,
            true);
      }
    }
    if (assetFilter == AssetFilter.FUTURES) {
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
        label("sxb.ui.workstation.name", "NAME"),
        WORKSTATION_MUTED);
    addWorkstationPassiveTextAt(
        rowX + headerColumns.changeLeft(),
        listHeaderY,
        Math.max(1f, headerColumns.changeWidth() - 2f),
        18f,
        marketPerformancePeriodText(marketPerformancePeriod),
        WORKSTATION_MUTED);
    if (!displaySnapshot().isPresent()) {
      addWorkstationTextAt(
          x,
          listRowsY + 2f,
          Math.max(100f, width - 12f),
          18f,
          label("sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_MUTED,
          false);
      return;
    }
    CommittedSnapshotV1 current = displaySnapshot().get();
    ensureSelectedMarket(current);
    workstationMarketUniverse =
        Collections.unmodifiableSet(new TreeSet<String>(current.markets().keySet()));
    workstationPositionUniverse = heldInstrumentIds(current);
    List<String> allIds = marketIdsForWatchlist(current);
    int pageCapacity = marketRowCapacity(height + (screensMarkets ? 20f : 0f));
    int pageCount = marketPageCount(allIds, pageCapacity);
    marketPage = Math.max(0, Math.min(marketPage, pageCount - 1));
    List<String> visibleIds =
        new ArrayList<String>(
            TradingListWindowV1.page(allIds, marketPage, Math.max(1, pageCapacity)));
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
          OPTION_MARKET_PREVIOUS_PAGE,
          marketPage > 0 ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
          marketPage > 0 ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
          marketPage > 0);
      addWorkstationTextAt(
          pageControlX + 25f,
          y,
          44f,
          18f,
          (marketPage + 1) + "/" + pageCount,
          WORKSTATION_MUTED,
          false);
      addWorkstationButtonAt(
          pageControlX + 75f,
          y,
          22f,
          18f,
          ">",
          OPTION_MARKET_NEXT_PAGE,
          marketPage + 1 < pageCount ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
          marketPage + 1 < pageCount ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
          marketPage + 1 < pageCount);
    }
    if (visibleIds.isEmpty()) {
      addWorkstationTextAt(
          x,
          listRowsY + 2f,
          Math.max(100f, width - 12f),
          18f,
          assetFilterEmptyText(),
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
              marketWatchNameText(instrumentId), Math.max(1f, columns.nameWidth() - 4f));
      String change =
          markets.shortenString(
              marketWatchChangeText(current, instrumentId, market),
              Math.max(1f, columns.changeWidth() - 2f));
      if (name == null || name.isEmpty()) {
        name = marketWatchNameText(instrumentId);
      }
      if (change == null || change.isEmpty()) {
        change = "-";
      }
      Color rowColor =
          instrumentId.equals(selectedInstrumentId)
              ? WORKSTATION_ACCENT
              : marketChangeColor(current, instrumentId, market);
      boolean watched = watchlistInstrumentIds.contains(instrumentId);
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
              () -> toggleWatchlistInstrument(instrumentId)));
      ButtonAPI button =
          addWorkstationListRowButtonAt(
              x + 22f,
              listRowsY + rowIndex * 22f,
              rowWidth,
              21f,
              "",
              OPTION_SELECT_MARKET_PREFIX + instrumentId,
              rowColor,
              instrumentId.equals(selectedInstrumentId),
              rowIndex);
      button.setChecked(instrumentId.equals(selectedInstrumentId));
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
  private void buildRetainedMarketRail() {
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
    if (assetFilterSlideFrom != null) {
      int previous = marketRailFilterIndex(assetFilterSlideFrom);
      int current = marketRailFilterIndex(assetFilter);
      if (previous >= 0 && current >= 0 && previous != current) {
        marketRailView.setTabSelectionSlide(previous, assetFilterSlideStartNanos);
      }
      assetFilterSlideFrom = null;
      assetFilterSlideStartNanos = Long.MIN_VALUE;
    }
    marketRailUiRoot = new UiRoot(marketRailView);
    for (UiNode target : marketRailView.focusTargets()) {
      marketRailUiRoot.registerFocusTarget(target);
    }
    marketRailLayoutDirty = true;
  }

  /** 从当前权威展示快照生成完整轨道内容；所有动作仍走既有工作台命令入口。 */
  private MarketRailContentV1 buildMarketRailContent() {
    List<MarketRailContentV1.ActionV1> tabs = new ArrayList<MarketRailContentV1.ActionV1>();
    for (AssetFilter filter : AssetFilter.values()) {
      if (!isStockRailAssetFilter(filter)) {
        continue;
      }
      String optionId = OPTION_ASSET_FILTER_PREFIX + filter.name();
      tabs.add(marketRailAction(optionId, assetFilterText(filter), assetFilter == filter));
    }
    boolean controlsVisible = navigation.current() != WorkspaceId.MARKETS;
    List<MarketRailContentV1.ActionV1> controls = new ArrayList<MarketRailContentV1.ActionV1>();
    if (controlsVisible) {
      controls.add(
          marketRailAction(
              OPTION_MARKET_SORT_CHANGE,
              marketSortText(MarketSort.CHANGE),
              marketSort == MarketSort.CHANGE));
      controls.add(
          marketRailAction(
              OPTION_MARKET_SORT_MARKET_CAP,
              marketSortText(MarketSort.MARKET_CAP),
              marketSort == MarketSort.MARKET_CAP));
      controls.add(
          marketRailAction(
              OPTION_MARKET_GROUP_FACTION,
              productLabel("sxb.ui.market.filter.faction", "Faction", "势力"),
              marketGroupByFaction));
      controls.add(
          marketRailAction(
              OPTION_MARKET_PERIOD_CYCLE,
              marketPerformancePeriodText(marketPerformancePeriod) + " >",
              true));
    }
    MarketRailContentV1.BuilderV1 builder =
        MarketRailContentV1.builder()
            .title(label("sxb.ui.workstation.market_watch", "MARKET WATCH"))
            .columns(
                label("sxb.ui.workstation.name", "NAME"),
                label("sxb.ui.workstation.last", "LAST"),
                marketPerformancePeriodText(marketPerformancePeriod))
            .tabs(tabs)
            .controls(controls)
            .emptyMessage(assetFilterEmptyText());
    Optional<CommittedSnapshotV1> displayed = displaySnapshot();
    if (!displayed.isPresent()) {
      return builder
          .countText("0")
          .emptyMessage(
              label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."))
          .build();
    }
    CommittedSnapshotV1 current = displayed.get();
    ensureSelectedMarket(current);
    List<String> allIds = marketIdsForWatchlist(current);
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    int viewHeight = Math.max(1, Math.round(marketBounds.height()));
    int pageCapacity = Math.max(1, MarketRailViewV1.rowCapacity(viewHeight, controlsVisible));
    int pageCount = marketPageCount(allIds, pageCapacity);
    marketPage = Math.max(0, Math.min(marketPage, pageCount - 1));
    List<String> visibleIds =
        new ArrayList<String>(
            TradingListWindowV1.page(allIds, marketPage, Math.max(1, pageCapacity)));
    MarketRailContentV1.PagerV1 pager = null;
    if (pageCount > 1) {
      pager =
          new MarketRailContentV1.PagerV1(
              (marketPage + 1) + "/" + pageCount,
              marketPage > 0,
              marketPage + 1 < pageCount,
              () -> buttonPressed(OPTION_MARKET_PREVIOUS_PAGE),
              () -> buttonPressed(OPTION_MARKET_NEXT_PAGE));
    }
    List<MarketRailContentV1.RowV1> rows =
        new ArrayList<MarketRailContentV1.RowV1>(visibleIds.size());
    for (String instrumentId : visibleIds) {
      FillStagedCommitMarketStateV1 market = current.markets().get(instrumentId);
      if (market == null) {
        continue;
      }
      String changeText = marketWatchChangeText(current, instrumentId, market);
      if (changeText == null || changeText.isEmpty()) {
        changeText = "-";
      }
      boolean selected = instrumentId.equals(selectedInstrumentId);
      MarketRailContentV1.ToneV1 tone = marketRailTone(current, instrumentId, market);
      rows.add(
          new MarketRailContentV1.RowV1(
              instrumentId,
              instrumentDisplayName(instrumentId),
              priceText(market.snapshot().cleanMark()),
              marketRailMetaText(instrumentId),
              changeText,
              tone,
              productLabel("sxb.ui.asset.stock", "Stock", "股票"),
              MarketRailContentV1.ToneV1.ACCENT,
              selected,
              watchlistInstrumentIds.contains(instrumentId),
              () -> buttonPressed(OPTION_SELECT_MARKET_PREFIX + instrumentId),
              () -> toggleWatchlistInstrument(instrumentId)));
    }
    return builder.countText(Integer.toString(allIds.size())).pager(pager).rows(rows).build();
  }

  private MarketRailContentV1.ActionV1 marketRailAction(
      String optionId, String text, boolean selected) {
    return new MarketRailContentV1.ActionV1(
        optionId,
        text,
        true,
        selected,
        selected ? MarketRailContentV1.ToneV1.ACCENT : MarketRailContentV1.ToneV1.MUTED,
        () -> buttonPressed(optionId));
  }

  private MarketRailContentV1.ToneV1 marketRailTone(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    ViewV1 summary = marketReturnSummary(snapshot, instrumentId, market);
    if (!summary.available()) {
      return MarketRailContentV1.ToneV1.TEXT;
    }
    long delta = summary.displayPriceRaw() - summary.referencePriceRaw();
    if (delta > 0L) {
      return MarketRailContentV1.ToneV1.POSITIVE;
    }
    if (delta < 0L) {
      return MarketRailContentV1.ToneV1.NEGATIVE;
    }
    return MarketRailContentV1.ToneV1.TEXT;
  }

  /** 轨道副行只显示可读势力名与目录短代码；缺少目录时省略，不暴露内部身份。 */
  private String marketRailMetaText(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return "";
    }
    String factionId = company.identity().factionId();
    String faction = factionDisplayName(factionId);
    if (faction == null || faction.trim().isEmpty() || faction.trim().equals(factionId)) {
      faction = "";
    }
    String ticker = "";
    Optional<CompanyCatalogEntryV1> entry =
        companyCatalog.findByCompanyId(company.identity().companyId());
    if (!entry.isPresent()) {
      String categoryId = CompanyCategoryResolverV1.resolve(company.identity().normalizedSector());
      entry = companyCatalog.findByFactionCategory(factionId, categoryId);
    }
    if (entry.isPresent()) {
      ticker = entry.get().ticker();
    }
    if (!faction.isEmpty() && !ticker.isEmpty()) {
      return faction + " · " + ticker;
    }
    return !faction.isEmpty() ? faction : ticker;
  }

  private static boolean isStockRailAssetFilter(AssetFilter filter) {
    return isAssetFilterVisible(filter)
        && (filter == AssetFilter.WATCHLIST
            || filter == AssetFilter.STOCKS
            || filter == AssetFilter.POSITIONS);
  }

  private static int marketRailFilterIndex(AssetFilter filter) {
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

  private void installMarketWatchToggleView(List<WatchlistToggleViewV1.Item> items) {
    TradingWorkstationLayoutV1.Bounds market = workstationLayout.marketWatch();
    marketWatchToggleView =
        new WatchlistToggleViewV1(
            Math.max(1, Math.round(market.width())),
            Math.max(1, Math.round(market.height())),
            items);
    marketWatchToggleUiRoot = new UiRoot(marketWatchToggleView);
    for (GlyphButton button : marketWatchToggleView.buttons()) {
      marketWatchToggleUiRoot.registerFocusTarget(button);
    }
    marketWatchToggleLayoutDirty = true;
  }

  private void clearMarketWatchToggleView() {
    marketWatchToggleUiRoot = null;
    marketWatchToggleView = null;
    marketWatchToggleLayoutDirty = false;
    marketRailUiRoot = null;
    marketRailView = null;
    marketRailLayoutDirty = false;
    marketRailWidth = 0;
    clearCompanyRailView();
  }

  private void clearCompanyRailView() {
    companyRailUiRoot = null;
    companyRailView = null;
    companyRailLayoutDirty = false;
    companyRailWidth = 0;
    companyRailFocusTargets = Collections.emptyList();
  }

  private void buildMarketScreenerView(float width, float height) {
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
        displaySnapshot().isPresent()
            ? marketScreenerContent(displaySnapshot().get(), viewWidth, viewHeight)
            : unavailableMarketScreenerContent();
    marketScreenerWidth = viewWidth;
    marketScreenerView = new MarketScreenerViewV1(viewWidth, viewHeight, content);
    marketScreenerUiRoot = new UiRoot(marketScreenerView);
    for (UiNode target : marketScreenerView.focusTargets()) {
      marketScreenerUiRoot.registerFocusTarget(target);
    }
    marketScreenerLayoutDirty = true;
  }

  private void clearMarketScreenerView() {
    marketScreenerUiRoot = null;
    marketScreenerView = null;
    marketScreenerLayoutDirty = false;
    marketScreenerWidth = 0f;
  }

  private void buildMarketInspectorView(float width, float height, CommittedSnapshotV1 current) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    ReadOnlyDataViewV1 view =
        new ReadOnlyDataViewV1(viewWidth, viewHeight, marketInspectorContent(current));
    installTradingInspectorView(viewWidth, view, view.focusTargets());
  }

  private ReadOnlyDataContentV1 marketInspectorContent(CommittedSnapshotV1 current) {
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(current);
    if (!selected.isPresent()) {
      return readOnlyUnavailableContent(
          label("sxb.ui.order.no_market", "No committed market is available."));
    }
    FillStagedCommitMarketStateV1 market = selected.get();
    String instrumentId = market.snapshot().instrumentId();
    ViewV1 session = currentSessionReturnSummary(current, instrumentId, market);
    ViewV1 period = marketReturnSummary(current, instrumentId, market);
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            label("sxb.ui.market.inspector.title", "市场信息")));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.FOCUS,
            instrumentDisplayName(instrumentId)));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            instrumentBusinessTitle(instrumentId)));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            marketReturnContentTone(session),
            priceText(market.snapshot().cleanMark())));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            marketReturnContentTone(session),
            label("sxb.ui.market.today_change", "今日")
                + " "
                + marketReturnText(session)
                + "   "
                + marketPerformancePeriodText(marketPerformancePeriod)
                + " "
                + marketReturnText(period)));
    String spreadText = "-";
    try {
      spreadText =
          priceDeltaText(
              Math.subtractExact(market.snapshot().ask().raw(), market.snapshot().bid().raw()));
    } catch (ArithmeticException ignored) {
      spreadText = "-";
    }
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            label("sxb.ui.market.bid", "买价")
                + " "
                + priceText(market.snapshot().bid())
                + "   "
                + label("sxb.ui.market.ask", "卖价")
                + " "
                + priceText(market.snapshot().ask())
                + "   "
                + label("sxb.ui.market.spread", "价差")
                + " "
                + spreadText));
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company != null) {
      blocks.add(
          ReadOnlyDataContentV1.text(
              ReadOnlyDataContentV1.TextRoleV1.CAPTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              label("sxb.ui.company.market_cap", "市值")
                  + " "
                  + companyMarketCapText(instrumentId, market)
                  + "   "
                  + label("sxb.ui.company.covered_markets", "覆盖市场")
                  + " "
                  + company.coveredMarketIds().size()
                  + "   "
                  + label("sxb.ui.company.last_observation", "最近观察")
                  + " "
                  + (company.lastValidObservationGameDay() < 0L
                      ? label("sxb.ui.company.not_available", "暂无")
                      : label("sxb.ui.company.observation_day", "观察日")
                          + " "
                          + StarsectorCampaignTime.gameDate(
                              company.lastValidObservationGameDay()))));
    }
    long units = 0L;
    for (CashTradingAccountReadViewV1.LotV1 position : current.positionLots()) {
      if (instrumentId.equals(position.instrumentId())) {
        try {
          units = Math.addExact(units, position.signedQuantityUnits());
        } catch (ArithmeticException overflow) {
          units = Long.MIN_VALUE;
          break;
        }
      }
    }
    int activeOrders = 0;
    for (OrderReadViewV1 order : current.activeOrders()) {
      if (instrumentId.equals(order.order().instrumentId())) {
        activeOrders++;
      }
    }
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            label("sxb.ui.company.position_units", "当前持仓")
                + " "
                + (units == Long.MIN_VALUE ? "-" : units)
                + "   "
                + label("sxb.ui.company.active_orders", "活动委托")
                + " "
                + activeOrders
                + "   "
                + label("sxb.ui.company.market_status", "市场状态")
                + " "
                + instrumentStatusText(market.instrumentStatus())));
    List<ReadOnlyDataContentV1.ActionV1> actions = new ArrayList<ReadOnlyDataContentV1.ActionV1>();
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "market-enter-trade",
            label("sxb.ui.market.enter_trade", "进入交易"),
            true,
            false,
            () -> buttonPressed(OPTION_SELECT_MARKET_PREFIX + instrumentId)));
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "market-watchlist",
            watchlistInstrumentIds.contains(instrumentId)
                ? label("sxb.ui.watchlist.remove", "移除自选")
                : label("sxb.ui.watchlist.add", "加入自选"),
            true,
            false,
            () -> buttonPressed(OPTION_WATCHLIST_TOGGLE)));
    blocks.add(ReadOnlyDataContentV1.actionList("", actions));
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  private MarketScreenerContentV1 marketScreenerContent(
      CommittedSnapshotV1 snapshot, int viewWidth, int viewHeight) {
    List<String> universe = sortedMarketIdsForActiveFilter(snapshot);
    List<MarketSectorAggregate> sectorAggregates = marketSectorAggregates(snapshot, universe);
    List<String> screened = marketScreenerFilteredIds(universe);
    int advancing = 0;
    int declining = 0;
    int unchanged = 0;
    int pending = 0;
    int failed = 0;
    for (String instrumentId : screened) {
      FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
      if (market == null) {
        failed++;
        continue;
      }
      ViewV1 summary = marketReturnSummary(snapshot, instrumentId, market);
      switch (summary.status()) {
        case AVAILABLE:
          if (summary.changePpm() > 0L) {
            advancing++;
          } else if (summary.changePpm() < 0L) {
            declining++;
          } else {
            unchanged++;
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
    StringBuilder lead = new StringBuilder();
    lead.append(screened.size()).append(" ").append(label("sxb.ui.runtime.markets", "上市公司"));
    if (marketSectorFilter != null) {
      lead.append("   ")
          .append(label("sxb.ui.market.sector_filter", "行业筛选"))
          .append(": ")
          .append(marketSectorDisplayName(marketSectorFilter));
    }
    lead.append("   ")
        .append(label("sxb.ui.market.advancing", "上涨"))
        .append(" ")
        .append(advancing)
        .append("   ")
        .append(label("sxb.ui.market.declining", "下跌"))
        .append(" ")
        .append(declining)
        .append("   ")
        .append(label("sxb.ui.market.unchanged", "平盘"))
        .append(" ")
        .append(unchanged)
        .append("   ")
        .append(label("sxb.ui.market.pending_history", "待历史"))
        .append(" ")
        .append(pending);
    if (failed > 0) {
      lead.append("   ")
          .append(label("sxb.ui.market.history_failed", "读取失败"))
          .append(" ")
          .append(failed);
    }
    StringBuilder detail = new StringBuilder();
    detail
        .append(label("sxb.ui.market.period_summary", "观察周期"))
        .append(" ")
        .append(marketPerformancePeriodText(marketPerformancePeriod))
        .append("   ")
        .append(label("sxb.ui.market.sector_breadth", "板块表现"));
    int breadthParts = 0;
    for (MarketSectorAggregate aggregate : sectorAggregates) {
      if (!aggregate.hasChange()) {
        continue;
      }
      detail
          .append(breadthParts == 0 ? "  " : "   ")
          .append(aggregate.name)
          .append(" ")
          .append(aggregate.returnText());
      breadthParts++;
      if (breadthParts >= 6) {
        break;
      }
    }
    if (breadthParts == 0) {
      detail.append("  ").append(label("sxb.ui.market.sector_history_pending", "板块历史仍在积累"));
    }
    List<MarketScreenerContentV1.ActionV1> toolbar =
        new ArrayList<MarketScreenerContentV1.ActionV1>();
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-sort-change",
            marketSortText(MarketSort.CHANGE),
            true,
            marketSort == MarketSort.CHANGE,
            () -> buttonPressed(OPTION_MARKET_SORT_CHANGE)));
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-sort-cap",
            marketSortText(MarketSort.MARKET_CAP),
            true,
            marketSort == MarketSort.MARKET_CAP,
            () -> buttonPressed(OPTION_MARKET_SORT_MARKET_CAP)));
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-group-faction",
            productLabel("sxb.ui.market.filter.faction", "Faction", "势力"),
            true,
            marketGroupByFaction,
            () -> buttonPressed(OPTION_MARKET_GROUP_FACTION)));
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-period",
            marketPerformancePeriodText(marketPerformancePeriod) + " >",
            true,
            false,
            () -> buttonPressed(OPTION_MARKET_PERIOD_CYCLE)));
    if (marketSectorFilter != null) {
      toolbar.add(
          new MarketScreenerContentV1.ActionV1(
              "market-clear-sector",
              label("sxb.ui.market.clear_sector", "清除行业")
                  + " · "
                  + marketSectorDisplayName(marketSectorFilter),
              true,
              false,
              () -> buttonPressed(OPTION_MARKET_SCREENER_CLEAR_SECTOR)));
    }

    List<MarketScreenerContentV1.ColumnV1> columns =
        marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST
            ? marketScreenerListColumns()
            : marketSectorRankingColumns();
    List<MarketScreenerContentV1.RowV1> rows;
    List<MarketScreenerContentV1.HeatmapTileV1> tiles = Collections.emptyList();
    MarketScreenerContentV1.PagerV1 pager = null;
    String listTitle =
        label("sxb.ui.market.list_title", "行情列表")
            + " · "
            + marketPerformancePeriodText(marketPerformancePeriod);
    String heatmapTitle =
        label("sxb.ui.market.heatmap_title", "板块热度")
            + " · "
            + marketPerformancePeriodText(marketPerformancePeriod);
    if (marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST) {
      int pageSize = MarketScreenerViewV1.listPageCapacity(viewHeight);
      int pageCount =
          Math.max(1, (screened.size() + Math.max(1, pageSize) - 1) / Math.max(1, pageSize));
      marketScreenerPage = Math.max(0, Math.min(marketScreenerPage, pageCount - 1));
      List<String> pageIds =
          new ArrayList<String>(
              TradingListWindowV1.page(screened, marketScreenerPage, Math.max(1, pageSize)));
      rows = marketScreenerRows(snapshot, pageIds);
      if (pageCount > 1) {
        pager =
            new MarketScreenerContentV1.PagerV1(
                label("sxb.ui.market.page", "页") + " " + (marketScreenerPage + 1) + "/" + pageCount,
                "<",
                ">",
                marketScreenerPage > 0,
                marketScreenerPage + 1 < pageCount,
                () -> buttonPressed(OPTION_MARKET_SCREENER_PREVIOUS),
                () -> buttonPressed(OPTION_MARKET_SCREENER_NEXT));
      }
    } else {
      int pageSize = MarketScreenerViewV1.heatmapPageCapacity(viewWidth, viewHeight);
      int pageCount =
          Math.max(
              1, (sectorAggregates.size() + Math.max(1, pageSize) - 1) / Math.max(1, pageSize));
      marketScreenerPage = Math.max(0, Math.min(marketScreenerPage, pageCount - 1));
      int from = Math.min(sectorAggregates.size(), marketScreenerPage * pageSize);
      int to = Math.min(sectorAggregates.size(), from + pageSize);
      List<MarketSectorAggregate> pageSectors = sectorAggregates.subList(from, to);
      tiles = marketSectorHeatTiles(pageSectors);
      rows = marketSectorRankingRows(pageSectors);
      if (pageCount > 1) {
        pager =
            new MarketScreenerContentV1.PagerV1(
                label("sxb.ui.market.sector_page", "板块页")
                    + " "
                    + (marketScreenerPage + 1)
                    + "/"
                    + pageCount,
                "<",
                ">",
                marketScreenerPage > 0,
                marketScreenerPage + 1 < pageCount,
                () -> buttonPressed(OPTION_MARKET_SCREENER_PREVIOUS),
                () -> buttonPressed(OPTION_MARKET_SCREENER_NEXT));
      }
    }
    String emptyMessage =
        screened.isEmpty()
            ? assetFilterEmptyText()
            : label("sxb.ui.market.sector_empty", "当前行业筛选没有可比较的公司。");
    return MarketScreenerContentV1.builder(
            label("sxb.ui.market.view.list", "列表"), label("sxb.ui.market.view.heatmap", "板块热度"))
        .selectedView(marketScreenerMode, this::selectMarketScreenerView)
        .toolbar(toolbar)
        .summary(lead.toString(), detail.toString())
        .list(
            marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
                ? label("sxb.ui.market.sector_ranking", "板块排行")
                : listTitle,
            columns,
            rows,
            marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
                ? (marketSectorFilter == null ? "" : "sector:" + marketSectorFilter)
                : (selectedInstrumentId == null ? "" : selectedInstrumentId),
            marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
                ? (row, index) ->
                    buttonPressed(
                        OPTION_MARKET_SCREENER_SECTOR_PREFIX
                            + row.rowId().substring("sector:".length()))
                : (row, index) -> buttonPressed(OPTION_MARKET_SCREENER_SELECT_PREFIX + row.rowId()))
        .heatmap(
            heatmapTitle,
            tiles,
            sectorId -> buttonPressed(OPTION_MARKET_SCREENER_SECTOR_PREFIX + sectorId))
        .pager(pager)
        .emptyMessage(emptyMessage)
        .footnote(label("sxb.ui.market.selection_hint", "选择公司只更新右侧详情；进入交易后才会打开下单票据。"))
        .build();
  }

  private MarketScreenerContentV1 unavailableMarketScreenerContent() {
    return MarketScreenerContentV1.builder(
            label("sxb.ui.market.view.list", "列表"), label("sxb.ui.market.view.heatmap", "板块热度"))
        .selectedView(marketScreenerMode, this::selectMarketScreenerView)
        .summary(
            label("sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
            "")
        .list(
            label("sxb.ui.market.list_title", "行情列表"),
            marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST
                ? marketScreenerListColumns()
                : marketSectorRankingColumns(),
            Collections.emptyList(),
            "",
            null)
        .heatmap(label("sxb.ui.market.heatmap_title", "板块热度"), Collections.emptyList(), null)
        .emptyMessage(
            label("sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."))
        .build();
  }

  private void selectMarketScreenerView(int index) {
    MarketScreenerContentV1.ViewV1 requested =
        index == 0 ? MarketScreenerContentV1.ViewV1.LIST : MarketScreenerContentV1.ViewV1.HEATMAP;
    if (requested != marketScreenerMode) {
      buttonPressed(OPTION_MARKET_SCREENER_VIEW_PREFIX + requested.name());
    }
  }

  private void shiftMarketScreenerPage(int delta) {
    if (!nativeWorkstation || workstationLayout == null || !displaySnapshot().isPresent()) {
      return;
    }
    CommittedSnapshotV1 snapshot = displaySnapshot().get();
    int pageCount =
        marketScreenerPageCount(
            snapshot,
            Math.round(workstationLayout.chart().width()),
            Math.round(workstationLayout.chart().height()));
    int next = Math.max(0, Math.min(pageCount - 1, marketScreenerPage + delta));
    if (next == marketScreenerPage) {
      return;
    }
    marketScreenerPage = next;
    renderLocal();
  }

  private int marketScreenerPageCount(CommittedSnapshotV1 snapshot, int viewWidth, int viewHeight) {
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

  private List<String> marketScreenerFilteredIds(List<String> universe) {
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

  private List<MarketScreenerContentV1.RowV1> marketScreenerRows(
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

  private List<MarketSectorAggregate> marketSectorAggregates(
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

  private List<MarketScreenerContentV1.HeatmapTileV1> marketSectorHeatTiles(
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

  private List<MarketScreenerContentV1.RowV1> marketSectorRankingRows(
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

  private List<MarketScreenerContentV1.ColumnV1> marketScreenerListColumns() {
    return Arrays.asList(
        new MarketScreenerContentV1.ColumnV1(
            label("sxb.ui.market.column.company", "公司"), 0.30f, 150, UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            label("sxb.ui.market.column.sector", "行业"), 0.14f, 84, UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            label("sxb.ui.market.column.last", "最新价"), 0.11f, 68, UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            label("sxb.ui.market.column.period", "周期涨跌"), 0.14f, 86, UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            label("sxb.ui.market.column.size", "资产规模"), 0.14f, 90, UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            label("sxb.ui.market.column.status", "状态"), 0.17f, 100, UiTextAlignment.LEFT));
  }

  private List<MarketScreenerContentV1.ColumnV1> marketSectorRankingColumns() {
    return Arrays.asList(
        new MarketScreenerContentV1.ColumnV1(
            label("sxb.ui.market.column.sector", "行业"), 0.26f, 120, UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            label("sxb.ui.market.column.period", "周期涨跌"), 0.16f, 86, UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            label("sxb.ui.market.column.breadth", "涨 / 跌 / 平"), 0.22f, 110, UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            label("sxb.ui.market.column.leader", "领涨公司"), 0.36f, 190, UiTextAlignment.LEFT));
  }

  private static ReadOnlyDataContentV1.ToneV1 marketReturnContentTone(ViewV1 summary) {
    if (!summary.available()) {
      return ReadOnlyDataContentV1.ToneV1.MUTED;
    }
    long change = summary.changePpm();
    return change > 0L
        ? ReadOnlyDataContentV1.ToneV1.POSITIVE
        : change < 0L ? ReadOnlyDataContentV1.ToneV1.NEGATIVE : ReadOnlyDataContentV1.ToneV1.TEXT;
  }

  private static MarketScreenerContentV1.ToneV1 marketReturnScreenerTone(ViewV1 summary) {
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

  /** 构建真实商品报价列表；商品页不显示成交量或伪可交易状态。 */
  private void buildCommodityMarketRows(
      TooltipMakerAPI markets, float x, float y, float width, float height) {
    addWorkstationTextAt(
        x,
        y,
        Math.max(100f, width - 12f),
        18f,
        productLabel("sxb.ui.commodity.list.title", "COMMODITIES", "商品"),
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
            productLabel("sxb.ui.commodity.column.name", "NAME", "名称"),
            productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK"),
            productLabel("sxb.ui.commodity.column.bid", "BID", "买价"),
            productLabel("sxb.ui.commodity.column.ask", "ASK", "卖价"),
            productLabel("sxb.ui.commodity.mid", "MID", "中间价"),
            productLabel("sxb.ui.commodity.column.markets", "MKTS", "市场")),
        WORKSTATION_MUTED,
        false);
    if (!productQuoteProvider.isPresent()) {
      addWorkstationTextAt(
          x,
          y + 44f,
          Math.max(100f, width - 12f),
          18f,
          productLabel(
              "sxb.ui.commodity.provider_unavailable",
              "Commodity quote provider is unavailable.",
              "商品报价接口不可用。"),
          WORKSTATION_MUTED,
          false);
      return;
    }
    if (!productQuoteView.isPresent()) {
      addWorkstationTextAt(
          x,
          y + 44f,
          Math.max(100f, width - 12f),
          18f,
          productQuoteReadError == null
              ? productLabel(
                  "sxb.ui.commodity.collecting",
                  "Collecting real commodity quotes. No synthetic rows are shown.",
                  "正在收集真实商品报价，不显示合成数据。")
              : productLabel(
                  "sxb.ui.commodity.unavailable",
                  "Commodity quotes are unavailable. Use Refresh to retry.",
                  "商品报价暂不可用，可使用刷新重试。"),
          WORKSTATION_MUTED,
          false);
      return;
    }
    List<ProductQuoteUiProvider.ProductQuoteV1> quotes =
        limited(productQuoteView.get().quotes(), marketRowCapacity(height - 42f));
    if (quotes.isEmpty()) {
      addWorkstationTextAt(
          x,
          y + 44f,
          Math.max(100f, width - 12f),
          18f,
          productLabel(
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
      String row = commodityMarketRowText(quote);
      ButtonAPI button =
          addWorkstationButtonAt(
              x,
              y + 44f + rowIndex * 22f,
              WorkstationTextBudgetV1.availableWidth(width, 12f),
              21f,
              row,
              OPTION_SELECT_COMMODITY_PREFIX + key.optionToken(),
              selectedCommodityKey != null && selectedCommodityKey.equals(key)
                  ? WORKSTATION_ACCENT
                  : WORKSTATION_TEXT,
              selectedCommodityKey != null && selectedCommodityKey.equals(key)
                  ? WORKSTATION_PANEL_ALT
                  : WORKSTATION_PANEL,
              true);
      button.setChecked(selectedCommodityKey != null && selectedCommodityKey.equals(key));
      button.setQuickMode(true);
      workstationMarketButtons.put(identity, button);
      workstationMarketButtonTexts.put(identity, row);
    }
  }

  /** 商品列表中只显示名称、真实报价时点和参与市场数。 */
  private String commodityMarketRowText(ProductQuoteUiProvider.ProductQuoteV1 quote) {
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

  private String shortenedProductName(ProductQuoteUiProvider.ProductQuoteKeyV1 key, int maximum) {
    return compactInstrumentName(commodityDisplayName(key), maximum);
  }

  private String commodityDisplayName(ProductQuoteUiProvider.ProductQuoteKeyV1 key) {
    rebuildProductDisplayNames();
    String name = productDisplayNames.get(key.identity());
    return name == null || name.trim().isEmpty() ? key.commodityId() : name;
  }

  /** 商品名称来自同一公开 EconomyAPI 快照；缺失时允许完整本地化 key 覆盖并回退到商品 ID。 */
  private void rebuildProductDisplayNames() {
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

  private String optionalPriceText(OptionalLong raw) {
    return raw.isPresent() ? priceText(Price.ofRaw(raw.getAsLong())) : "-";
  }

  private static String commodityTickText(long gameDay, long tick) {
    return StarsectorCampaignTime.gameDate(gameDay) + "/" + tick;
  }

  private List<String> marketIdsForWatchlist(CommittedSnapshotV1 snapshot) {
    return limited(sortedMarketIdsForActiveFilter(snapshot), MAX_RENDERED_WATCHLIST_ROWS);
  }

  private List<String> sortedMarketIdsForActiveFilter(CommittedSnapshotV1 snapshot) {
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
  private void collapseCatalogDuplicateInstruments(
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

  private static Set<String> heldInstrumentIds(CommittedSnapshotV1 snapshot) {
    TreeSet<String> held = new TreeSet<String>();
    for (CashTradingAccountReadViewV1.LotV1 position : snapshot.positionLots()) {
      if (position.signedQuantityUnits() > 0L) {
        held.add(position.instrumentId());
      }
    }
    return held;
  }

  /** 自选默认空列表；只在玩家明确添加时写入，避免新档自动灌入公司列表。 */
  private void ensureWatchlistInitialized() {
    if (watchlistInitialized) {
      return;
    }
    watchlistInitialized = true;
  }

  private static Set<String> activeOrderInstrumentIds(CommittedSnapshotV1 snapshot) {
    Set<String> result = new TreeSet<String>();
    for (OrderReadViewV1 order : snapshot.activeOrders()) {
      result.add(order.order().instrumentId());
    }
    return result;
  }

  private static boolean hasCurrentEconomicCoverage(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
    return market != null && market.participantContext().isPresent();
  }

  /** 公开股票列表只接受有正式目录身份的公司；持仓仍由持仓视图保留。 */
  private boolean isCatalogBackedInstrument(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company != null
        && companyCatalogEligibility.publicGroupKey(company.identity()).isPresent();
  }

  /** 从战役持久内存恢复行情收益周期；非法值回退到周。 */
  private MarketPerformancePeriodV1 loadMarketPerformancePeriodPreference() {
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

  private void saveMarketPerformancePeriodPreference() {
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
  private boolean loadWatchlistPreference() {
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

  private void saveWatchlistPreference() {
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

  private void toggleSelectedWatchlistInstrument() {
    if (isCommodityWorkspaceActive()) {
      setFeedback(
          productLabel(
              "sxb.ui.commodity.watchlist_unavailable",
              "Commodity contracts are not part of the equity watchlist.",
              "商品合约不属于股票自选列表。"),
          true);
      render();
      return;
    }
    if (selectedInstrumentId == null) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      render();
      return;
    }
    toggleWatchlistInstrument(selectedInstrumentId);
  }

  private void toggleWatchlistInstrument(String instrumentId) {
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

  private Comparator<String> marketComparator(CommittedSnapshotV1 snapshot) {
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

  private String assetFilterText(AssetFilter filter) {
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

  private static boolean isAssetFilterVisible(AssetFilter filter) {
    return !STOCK_ONLY_PRODUCT_SCOPE
        || filter == AssetFilter.WATCHLIST
        || filter == AssetFilter.STOCKS
        || filter == AssetFilter.POSITIONS;
  }

  private static AssetFilter stockOnlyAssetFilter(AssetFilter requested) {
    return isAssetFilterVisible(requested) ? requested : AssetFilter.STOCKS;
  }

  private String marketSortText(MarketSort sort) {
    switch (sort) {
      case CHANGE:
        return label("sxb.ui.sort.change", "涨跌");
      case MARKET_CAP:
        return label("sxb.ui.sort.market_cap", "市值");
      default:
        throw new AssertionError("unreachable market sort");
    }
  }

  private static String nextFilterValue(String current, List<String> values) {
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

  private void cycleMarketPerformancePeriod() {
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
    renderLocal();
  }

  private String marketPerformancePeriodText(MarketPerformancePeriodV1 period) {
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

  private String assetFilterEmptyText() {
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

  /** 按当前页面选择共享 retained 上下文条；商品详情保持独立渲染路径。 */
  private void buildWorkstationQuoteRegion(float x, float y, float width, float height) {
    if (usesRetainedStockContextHeader()) {
      installContextHeaderView(
          Math.max(1, Math.round(width)),
          Math.max(1, Math.round(height)),
          stockContextHeaderContent());
      return;
    }
    if (isSecondaryWorkspace(navigation.current())) {
      buildSecondaryWorkspaceHeader(navigation.current(), x, y, width, height);
    } else if (navigation.current() == WorkspaceId.MARKETS) {
      buildMarketWorkspaceHeader(x, y, width, height);
    } else {
      buildWorkstationCenter(x, y, width, height);
    }
  }

  private boolean usesRetainedStockContextHeader() {
    if (isSecondaryWorkspace(navigation.current())) {
      return true;
    }
    return !isCommodityDetailActive() && !isCommodityWorkspaceActive();
  }

  private void installContextHeaderView(
      int viewWidth, int viewHeight, ContextHeaderContentV1 content) {
    contextHeaderWidth = viewWidth;
    contextHeaderView = new ContextHeaderViewV1(viewWidth, viewHeight, content);
    contextHeaderUiRoot = new UiRoot(contextHeaderView);
    for (UiNode target : contextHeaderView.focusTargets()) {
      contextHeaderUiRoot.registerFocusTarget(target);
    }
    contextHeaderLayoutDirty = true;
  }

  private void clearContextHeaderView() {
    contextHeaderUiRoot = null;
    contextHeaderView = null;
    contextHeaderLayoutDirty = false;
    contextHeaderWidth = 0;
  }

  private ContextHeaderContentV1 stockContextHeaderContent() {
    WorkspaceId workspace = navigation.current();
    CommittedSnapshotV1 current = displaySnapshot().orElse(null);
    if (current == null) {
      CompanyCatalogMigrationUiPort.PreviewV1 migrationPreview = companyCatalogMigrationPreview;
      if (migrationPreview != null
          && (migrationPreview.state() == CompanyCatalogMigrationUiPort.StateV1.READY
              || migrationPreview.state() == CompanyCatalogMigrationUiPort.StateV1.BLOCKED)) {
        return applyContextHeaderFeedback(
            ContextHeaderContentV1.builder()
                .leading(contextHeaderTitle(workspace), ContextHeaderContentV1.ToneV1.ACCENT)
                .trailing(
                    companyCatalogMigrationPreviewHeadline(migrationPreview),
                    "",
                    companyCatalogMigrationHeaderTone(migrationPreview))
                .detail(
                    companyCatalogMigrationPreviewDetail(migrationPreview),
                    companyCatalogMigrationHeaderTone(migrationPreview))
                .action(
                    new ContextHeaderContentV1.ActionV1(
                        OPTION_COMPANY_MIGRATION_REVIEW,
                        companyCatalogMigrationActionLabel(),
                        true,
                        false,
                        companyCatalogMigrationHeaderTone(migrationPreview),
                        () -> buttonPressed(OPTION_COMPANY_MIGRATION_REVIEW))));
      }
      return applyContextHeaderFeedback(
          ContextHeaderContentV1.builder()
              .leading(contextHeaderTitle(workspace), ContextHeaderContentV1.ToneV1.ACCENT)
              .detail(
                  label(
                      "sxb.ui.runtime.unavailable",
                      "The trading service is temporarily unavailable."),
                  ContextHeaderContentV1.ToneV1.MUTED));
    }
    switch (workspace) {
      case INSTRUMENT:
        return applyContextHeaderFeedback(instrumentContextHeaderContent(current));
      case MARKETS:
        return applyContextHeaderFeedback(marketContextHeaderContent(current));
      case ORDERS:
        return applyContextHeaderFeedback(ordersContextHeaderContent(current));
      case ACCOUNT:
        return applyContextHeaderFeedback(accountContextHeaderContent(current));
      case COMPANY_RESEARCH:
        return applyContextHeaderFeedback(companyContextHeaderContent(current));
      case DIAGNOSTICS:
        return applyContextHeaderFeedback(diagnosticsContextHeaderContent(current));
      default:
        return applyContextHeaderFeedback(
            ContextHeaderContentV1.builder()
                .leading(contextHeaderTitle(workspace), ContextHeaderContentV1.ToneV1.ACCENT)
                .detail(
                    label(
                        "sxb.ui.runtime.unavailable",
                        "The trading service is temporarily unavailable."),
                    ContextHeaderContentV1.ToneV1.MUTED));
    }
  }

  private CompanyCatalogMigrationUiPort.PreviewV1 effectiveCompanyCatalogMigrationPreview() {
    return companyCatalogMigrationPreview == null
        ? unavailableCompanyCatalogMigrationPreviewView()
        : companyCatalogMigrationPreview;
  }

  private ContextHeaderContentV1.ToneV1 companyCatalogMigrationHeaderTone(
      CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    switch (preview.state()) {
      case READY:
        return ContextHeaderContentV1.ToneV1.ACCENT;
      case BLOCKED:
        return ContextHeaderContentV1.ToneV1.WARNING;
      case UNAVAILABLE:
        return ContextHeaderContentV1.ToneV1.WARNING;
      case NONE:
      default:
        return ContextHeaderContentV1.ToneV1.INFO;
    }
  }

  private String companyCatalogMigrationActionLabel() {
    CompanyCatalogMigrationUiPort.PreviewV1 preview = effectiveCompanyCatalogMigrationPreview();
    switch (preview.state()) {
      case READY:
        return label("sxb.ui.company_migration.action_confirm", "复核并确认");
      case BLOCKED:
        return label("sxb.ui.company_migration.action_blocked", "查看迁移阻断");
      case UNAVAILABLE:
        return label("sxb.ui.company_migration.action_retry", "重试迁移检查");
      case NONE:
      default:
        return label("sxb.ui.company_migration.action_review", "公司身份迁移");
    }
  }

  private ContextHeaderContentV1 applyContextHeaderFeedback(
      ContextHeaderContentV1.BuilderV1 builder) {
    if (feedback != null && !feedback.isEmpty()) {
      builder.detailRight(
          contextHeaderCopy(feedback, 220),
          feedbackError
              ? ContextHeaderContentV1.ToneV1.WARNING
              : ContextHeaderContentV1.ToneV1.POSITIVE);
    }
    return builder.build();
  }

  private ContextHeaderContentV1.BuilderV1 instrumentContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    ensureSelectedMarket(snapshot);
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return ContextHeaderContentV1.builder()
          .leading(contextHeaderTitle(WorkspaceId.INSTRUMENT), ContextHeaderContentV1.ToneV1.ACCENT)
          .detail(
              label("sxb.ui.order.no_market", "No committed market is available."),
              ContextHeaderContentV1.ToneV1.MUTED);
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
                + priceDeltaText(delta)
                + "  "
                + priceChangePercent(previous.get(), market.snapshot().cleanMark());
      } catch (ArithmeticException ignored) {
        changeText = "-";
      }
    }
    long units = 0L;
    BigDecimal cost = BigDecimal.ZERO;
    try {
      for (CashTradingAccountReadViewV1.LotV1 position : snapshot.positionLots()) {
        if (instrumentId.equals(position.instrumentId())) {
          units = Math.addExact(units, position.signedQuantityUnits());
          cost =
              cost.add(
                  position
                      .costPerUnit()
                      .toBigDecimal()
                      .multiply(BigDecimal.valueOf(position.signedQuantityUnits())));
        }
      }
    } catch (ArithmeticException overflow) {
      units = 0L;
      cost = BigDecimal.ZERO;
    }
    String positionLine = label("sxb.ui.company.position_units", "Position") + " " + units;
    if (units > 0L) {
      BigDecimal average =
          cost.divide(BigDecimal.valueOf(units), Money.DECIMAL_SCALE, RoundingMode.HALF_UP);
      positionLine +=
          "   "
              + label("sxb.ui.workstation.average_cost", "Average cost")
              + " "
              + average.stripTrailingZeros().toPlainString();
    }
    String riskLine = label("sxb.ui.runtime.risk", "Risk") + " " + riskStateText(snapshot);
    if (snapshot.riskResult().isPresent()
        && snapshot.riskResult().get().snapshot().isPresent()
        && snapshot.riskResult().get().snapshot().get().marginRatioPpm().isPresent()) {
      riskLine +=
          "   "
              + label("sxb.ui.runtime.margin_ratio", "Margin ratio")
              + " "
              + BigDecimal.valueOf(
                      snapshot.riskResult().get().snapshot().get().marginRatioPpm().getAsLong(), 4)
                  .stripTrailingZeros()
                  .toPlainString()
              + "%";
    }
    String watchlistLabel =
        selectedInstrumentId != null && watchlistInstrumentIds.contains(selectedInstrumentId)
            ? label("sxb.ui.watchlist.remove", "Remove watchlist")
            : label("sxb.ui.watchlist.add", "Add watchlist");
    ContextHeaderContentV1.BuilderV1 builder =
        ContextHeaderContentV1.builder()
            .leading(
                contextHeaderCopy(instrumentBusinessTitle(instrumentId), 240),
                ContextHeaderContentV1.ToneV1.ACCENT)
            .trailing(
                priceText(market.snapshot().cleanMark()),
                changeText,
                contextHeaderToneForColor(directionColor(delta)))
            .detail(
                label("sxb.ui.runtime.bid", "BID")
                    + " "
                    + priceText(market.snapshot().bid())
                    + "   "
                    + label("sxb.ui.runtime.ask", "ASK")
                    + " "
                    + priceText(market.snapshot().ask())
                    + "   "
                    + label("sxb.ui.runtime.spread", "SPREAD")
                    + " "
                    + rawPriceText(
                        Math.max(0L, market.snapshot().ask().raw() - market.snapshot().bid().raw()))
                    + "   "
                    + label("sxb.ui.runtime.cash_balance", "Cash balance")
                    + " "
                    + money(snapshot.account().cashFree().minorUnits()),
                ContextHeaderContentV1.ToneV1.MUTED)
            .detailRight(
                contextHeaderCopy(positionLine + "   " + riskLine, 256),
                units > 0L ? ContextHeaderContentV1.ToneV1.ACCENT : contextHeaderRiskTone(snapshot))
            .action(
                new ContextHeaderContentV1.ActionV1(
                    "context-watchlist-toggle",
                    watchlistLabel,
                    selectedInstrumentId != null,
                    false,
                    ContextHeaderContentV1.ToneV1.INFO,
                    () -> buttonPressed(OPTION_WATCHLIST_TOGGLE)));
    return builder;
  }

  private ContextHeaderContentV1.BuilderV1 marketContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    List<String> ids = sortedMarketIdsForActiveFilter(snapshot);
    int advancing = 0;
    int declining = 0;
    int unchanged = 0;
    int pending = 0;
    int failed = 0;
    String bestName = "";
    String worstName = "";
    ViewV1 bestReturn = null;
    ViewV1 worstReturn = null;
    long bestPpm = Long.MIN_VALUE;
    long worstPpm = Long.MAX_VALUE;
    for (String instrumentId : ids) {
      FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
      if (market == null) {
        failed++;
        continue;
      }
      ViewV1 summary = marketReturnSummary(snapshot, instrumentId, market);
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
          if (changePpm > bestPpm) {
            bestPpm = changePpm;
            bestName = instrumentDisplayName(instrumentId);
            bestReturn = summary;
          }
          if (changePpm < worstPpm) {
            worstPpm = changePpm;
            worstName = instrumentDisplayName(instrumentId);
            worstReturn = summary;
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
    String breadth =
        advancing
            + " "
            + label("sxb.ui.market.advancing", "Advancing")
            + " / "
            + declining
            + " "
            + label("sxb.ui.market.declining", "Declining")
            + " / "
            + unchanged
            + " "
            + label("sxb.ui.market.unchanged", "Unchanged")
            + "   "
            + label("sxb.ui.market.pending_history", "Pending history")
            + " "
            + pending
            + (failed > 0
                ? "   " + label("sxb.ui.market.history_failed", "History failed") + " " + failed
                : "");
    StringBuilder sectorSummary = new StringBuilder();
    int shownSectors = 0;
    for (MarketSectorAggregate aggregate : marketSectorAggregates(snapshot, ids)) {
      if (!aggregate.hasChange()) {
        continue;
      }
      if (shownSectors > 0) {
        sectorSummary.append("   ");
      }
      sectorSummary.append(aggregate.name).append(' ').append(aggregate.returnText());
      if (++shownSectors >= 2) {
        break;
      }
    }
    String right =
        bestName.isEmpty() || bestReturn == null
            ? ""
            : label("sxb.ui.market.leader_gain", "Leader")
                + " "
                + bestName
                + " "
                + marketReturnText(bestReturn)
                + (worstName.isEmpty() || worstReturn == null
                    ? ""
                    : "   "
                        + label("sxb.ui.market.leader_loss", "Laggard")
                        + " "
                        + worstName
                        + " "
                        + marketReturnText(worstReturn));
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.MARKETS), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            ids.size() + " " + label("sxb.ui.market.listed_companies", "listed companies"),
            breadth,
            ContextHeaderContentV1.ToneV1.INFO)
        .detail(
            label("sxb.ui.market.period_summary", "Period")
                + " "
                + marketPerformancePeriodText(marketPerformancePeriod)
                + "   "
                + label("sxb.ui.market.sector_breadth", "Sector performance")
                + " "
                + (sectorSummary.length() == 0
                    ? label(
                        "sxb.ui.market.sector_history_pending",
                        "Sector history is still being collected")
                    : sectorSummary.toString()),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(right, ContextHeaderContentV1.ToneV1.INFO);
  }

  private ContextHeaderContentV1.BuilderV1 ordersContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    String riskLine = label("sxb.ui.runtime.risk", "RISK") + " " + riskStateText(snapshot);
    if (terminalOrderHistory) {
      int completed = 0;
      int cancelled = 0;
      int expired = 0;
      int rejected = 0;
      for (OrderReadViewV1 view : snapshot.terminalOrders()) {
        switch (view.order().status()) {
          case COMPLETED:
            completed++;
            break;
          case CANCELLED:
          case PARTIALLY_FILLED_CANCELLED:
            cancelled++;
            break;
          case EXPIRED:
            expired++;
            break;
          case REJECTED:
            rejected++;
            break;
          default:
            break;
        }
      }
      StringBuilder summary = new StringBuilder();
      appendCount(summary, orderStatusText(OrderStatus.COMPLETED), completed);
      appendCount(summary, orderStatusText(OrderStatus.CANCELLED), cancelled);
      appendCount(summary, orderStatusText(OrderStatus.EXPIRED), expired);
      appendCount(summary, orderStatusText(OrderStatus.REJECTED), rejected);
      return ContextHeaderContentV1.builder()
          .leading(contextHeaderTitle(WorkspaceId.ORDERS), ContextHeaderContentV1.ToneV1.ACCENT)
          .trailing(
              snapshot.terminalOrders().size()
                  + " "
                  + label("sxb.ui.orders.history_orders", "historical orders"),
              summary.toString(),
              ContextHeaderContentV1.ToneV1.INFO)
          .detail(
              label(
                  "sxb.ui.orders.history_summary", "Order history is read-only and sorted stably."),
              ContextHeaderContentV1.ToneV1.MUTED)
          .detailRight(riskLine, contextHeaderRiskTone(snapshot));
    }
    int buys = 0;
    int sells = 0;
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      if (view.order().side() == OrderSide.BUY) {
        buys++;
      } else {
        sells++;
      }
    }
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.ORDERS), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            snapshot.activeOrders().size()
                + " "
                + label("sxb.ui.orders.active_orders", "working orders"),
            snapshot.terminalOrders().size()
                + " "
                + label("sxb.ui.orders.history_orders", "historical orders"),
            ContextHeaderContentV1.ToneV1.INFO)
        .detail(
            label("sxb.ui.ticket.buy", "BUY")
                + " "
                + buys
                + "   "
                + label("sxb.ui.ticket.sell", "SELL")
                + " "
                + sells
                + "   "
                + label("sxb.ui.runtime.reserved", "RESERVED")
                + " "
                + money(snapshot.account().orderReserved().minorUnits())
                + "   "
                + label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + money(snapshot.account().cashFree().minorUnits()),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(riskLine, contextHeaderRiskTone(snapshot));
  }

  private ContextHeaderContentV1.BuilderV1 accountContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    CashTradingAccountReadViewV1 account = snapshot.account();
    long netAssets = accountNetAssetsMinorUnits(snapshot);
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.ACCOUNT), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            label("sxb.ui.account.net_assets", "Net assets")
                + " "
                + (netAssets == Long.MIN_VALUE ? "-" : money(netAssets)),
            label("sxb.ui.runtime.available_to_withdraw", "Withdrawable")
                + " "
                + money(snapshot.availableToWithdrawMinorUnits()),
            ContextHeaderContentV1.ToneV1.ACCENT)
        .detail(
            label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + money(account.cashFree().minorUnits())
                + "   "
                + label("sxb.ui.runtime.reserved", "RESERVED")
                + " "
                + money(account.orderReserved().minorUnits())
                + "   "
                + label("sxb.ui.runtime.position_value", "POSITION VALUE")
                + " "
                + money(snapshot.positionValueMinorUnits()),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            label("sxb.ui.runtime.risk", "Risk")
                + " "
                + riskStateText(snapshot)
                + "   "
                + label("sxb.ui.runtime.margin_ratio", "Margin ratio")
                + " "
                + (snapshot.riskResult().flatMap(result -> result.snapshot()).isPresent()
                    ? marginRatioText(snapshot.riskResult().get().snapshot().get())
                    : "-"),
            contextHeaderRiskTone(snapshot));
  }

  private ContextHeaderContentV1.BuilderV1 companyContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    Optional<CompanyCatalogEntryV1> catalogCompany = selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      CompanyCatalogEntryV1 entry = catalogCompany.get();
      return ContextHeaderContentV1.builder()
          .leading(
              contextHeaderCopy(
                  label("sxb.ui.context.company_research", "Company research")
                      + " · "
                      + catalogCompanyDisplayName(entry, localization.requestedLocale()),
                  240),
              ContextHeaderContentV1.ToneV1.ACCENT)
          .trailing(
              catalogCompanyShortStatusText(entry),
              label("sxb.ui.company.not_listed_short", "No listed instrument in this save"),
              ContextHeaderContentV1.ToneV1.INFO)
          .detail(
              productLabel("sxb.ui.company.faction", "Faction", "势力")
                  + " "
                  + factionDisplayName(entry.factionId())
                  + "   "
                  + productLabel("sxb.ui.company.industry", "Industry", "行业")
                  + " "
                  + companyCategoryDisplayName(entry.categoryId())
                  + "   "
                  + label("sxb.ui.company.catalog_state", "Catalog state")
                  + " "
                  + catalogCompanyStatusText(entry),
              ContextHeaderContentV1.ToneV1.MUTED);
    }
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return ContextHeaderContentV1.builder()
          .leading(
              contextHeaderTitle(WorkspaceId.COMPANY_RESEARCH),
              ContextHeaderContentV1.ToneV1.ACCENT)
          .detail(
              label("sxb.ui.company.not_available", "No listed company is selected."),
              ContextHeaderContentV1.ToneV1.MUTED);
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    ViewV1 sessionReturn = currentSessionReturnSummary(snapshot, instrumentId, selected.get());
    return ContextHeaderContentV1.builder()
        .leading(
            contextHeaderCopy(
                label("sxb.ui.context.company_research", "Company research")
                    + " · "
                    + instrumentDisplayName(instrumentId),
                240),
            ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            label("sxb.ui.workstation.last", "LAST")
                + " "
                + priceText(selected.get().snapshot().cleanMark()),
            marketReturnText(sessionReturn),
            contextHeaderToneForColor(marketChangeColor(snapshot, instrumentId, selected.get())))
        .detail(
            company == null
                ? label("sxb.ui.company.not_available", "Company identity is unavailable.")
                : label("sxb.ui.company.faction", "Faction")
                    + " "
                    + factionDisplayName(company.identity().factionId())
                    + "   "
                    + label("sxb.ui.company.industry", "Industry")
                    + " "
                    + sectorDisplayName(company.identity().normalizedSector())
                    + "   "
                    + label("sxb.ui.company.lifecycle_status", "Status")
                    + " "
                    + companyLifecycleText(company.instrumentLifecycle())
                    + "   "
                    + label("sxb.ui.company.observation_windows", "Observation periods")
                    + " "
                    + company.validObservationWindows()
                    + "   "
                    + label("sxb.ui.company.covered_markets", "Covered markets")
                    + " "
                    + company.coveredMarketIds().size(),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            company == null
                ? ""
                : label("sxb.ui.company.coverage", "Data coverage")
                    + " "
                    + BigDecimal.valueOf(company.coverage().ppm(), 4)
                        .stripTrailingZeros()
                        .toPlainString()
                    + "%",
            ContextHeaderContentV1.ToneV1.INFO);
  }

  private ContextHeaderContentV1.BuilderV1 diagnosticsContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    PersistenceStatusSummaryV1 status = safePersistenceStatus();
    boolean saveReady = status.writeAllowed() && status.writePipelineEnabled();
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.DIAGNOSTICS), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            label(
                status.writeAllowed()
                    ? "sxb.ui.diagnostic.overall.ok"
                    : "sxb.ui.diagnostic.overall.blocked",
                status.writeAllowed() ? "SYSTEM HEALTHY" : "SYSTEM BLOCKED"),
            label(
                saveReady ? "sxb.ui.status.save_ready" : "sxb.ui.status.save_blocked",
                saveReady ? "Save ready · writer enabled" : "Save read-only · writer disabled"),
            saveReady
                ? ContextHeaderContentV1.ToneV1.SUCCESS
                : ContextHeaderContentV1.ToneV1.CRITICAL)
        .detail(
            snapshot.markets().size()
                + " "
                + label("sxb.ui.market.listed_companies", "listed companies")
                + "   "
                + snapshot.activeOrders().size()
                + " "
                + label("sxb.ui.orders.active_orders", "working orders")
                + "   "
                + label("sxb.ui.runtime.positions", "POSITIONS")
                + " "
                + snapshot.positionLots().size()
                + "   "
                + label("sxb.ui.runtime.risk", "RISK")
                + " "
                + riskStateText(snapshot),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            label("sxb.ui.diagnostic.export_ready", "Logs and export ready"),
            ContextHeaderContentV1.ToneV1.INFO);
  }

  private String contextHeaderTitle(WorkspaceId workspace) {
    WorkspaceId canonical = WorkspaceId.canonicalForNavigation(workspace);
    switch (canonical) {
      case INSTRUMENT:
        return label("sxb.ui.nav.instrument_short", "Trading");
      case MARKETS:
        return label("sxb.ui.context.markets", "Market overview");
      case ORDERS:
        return label("sxb.ui.context.orders", "Order management");
      case ACCOUNT:
        return label("sxb.ui.nav.accounts_risk", "Portfolio & risk");
      case COMPANY_RESEARCH:
        return label("sxb.ui.context.company_research", "Company research");
      case DIAGNOSTICS:
        return label("sxb.ui.context.diagnostics", "System diagnostics");
      default:
        throw new IllegalArgumentException("unsupported workspace: " + workspace);
    }
  }

  private static ContextHeaderContentV1.ToneV1 contextHeaderRiskTone(CommittedSnapshotV1 snapshot) {
    if (!snapshot.riskResult().isPresent()) {
      return ContextHeaderContentV1.ToneV1.WARNING;
    }
    Optional<StockRiskSnapshotV1> risk = snapshot.riskResult().get().snapshot();
    if (!risk.isPresent()) {
      return ContextHeaderContentV1.ToneV1.WARNING;
    }
    switch (risk.get().status()) {
      case HEALTHY:
        return ContextHeaderContentV1.ToneV1.SUCCESS;
      case NO_EXPOSURE:
        return ContextHeaderContentV1.ToneV1.MUTED;
      case WARNING:
      case MARGIN_CALL:
        return ContextHeaderContentV1.ToneV1.WARNING;
      case LIQUIDATION_REQUIRED:
        return ContextHeaderContentV1.ToneV1.CRITICAL;
      default:
        return ContextHeaderContentV1.ToneV1.MUTED;
    }
  }

  private static void appendCount(StringBuilder text, String label, int count) {
    if (count <= 0) {
      return;
    }
    if (text.length() > 0) {
      text.append(" / ");
    }
    text.append(label).append(' ').append(count);
  }

  private static ContextHeaderContentV1.ToneV1 contextHeaderToneForColor(Color color) {
    if (color == null) {
      return ContextHeaderContentV1.ToneV1.TEXT;
    }
    if (Color.GREEN.equals(color)
        || WORKSTATION_UP.equals(color)
        || WORKSTATION_BUY.equals(color)) {
      return ContextHeaderContentV1.ToneV1.POSITIVE;
    }
    if (Color.RED.equals(color)
        || WORKSTATION_DOWN.equals(color)
        || WORKSTATION_SELL.equals(color)) {
      return ContextHeaderContentV1.ToneV1.NEGATIVE;
    }
    if (Color.ORANGE.equals(color) || WORKSTATION_WARM.equals(color)) {
      return ContextHeaderContentV1.ToneV1.WARNING;
    }
    if (WORKSTATION_INFO.equals(color)) {
      return ContextHeaderContentV1.ToneV1.INFO;
    }
    if (WORKSTATION_ACCENT.equals(color)) {
      return ContextHeaderContentV1.ToneV1.ACCENT;
    }
    if (Color.LIGHT_GRAY.equals(color) || WORKSTATION_MUTED.equals(color)) {
      return ContextHeaderContentV1.ToneV1.MUTED;
    }
    return ContextHeaderContentV1.ToneV1.TEXT;
  }

  private static String contextHeaderCopy(String value, int maximumCodePoints) {
    if (value == null) {
      return "";
    }
    int count = value.codePointCount(0, value.length());
    if (count <= maximumCodePoints) {
      return value;
    }
    int end = value.offsetByCodePoints(0, Math.max(0, maximumCodePoints - 3));
    return value.substring(0, end) + "...";
  }

  private void buildWorkstationCenter(float x, float y, float width, float height) {
    TooltipMakerAPI center = addWorkstationElement(x, y, width, height, false, false);
    addWorkstationFeedback(center);
    if (isCommodityDetailActive() && navigation.current() != WorkspaceId.MARKETS) {
      renderWorkstationCommodityQuote(center, width);
      return;
    }
    if (isCommodityWorkspaceActive()) {
      renderWorkstationCommoditySummary(center, width);
      return;
    }
    if (!displaySnapshot().isPresent()) {
      center.addPara(
          label("sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          8f);
      return;
    }
    CommittedSnapshotV1 current = displaySnapshot().get();
    ensureSelectedMarket(current);
    switch (navigation.current()) {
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
            "secondary workspace must use its dedicated page content: " + navigation.current());
      default:
        throw new IllegalStateException("unsupported workspace: " + navigation.current());
    }
  }

  /** 市场工作区顶部只显示当前筛选和范围，完整市场表由下方主内容承载。 */
  private void buildMarketWorkspaceHeader(float x, float y, float width, float height) {
    TooltipMakerAPI ui = addWorkstationElement(x, y, width, height, false, false);
    ui.setParaSmallOrbitron();
    addFittedPara(
        ui,
        label("sxb.ui.nav.markets", "MARKET SCREENER").toUpperCase(Locale.ROOT),
        WORKSTATION_MUTED,
        0f);
    ui.setParaFontDefault();
    if (displaySnapshot().isPresent()) {
      List<String> ids = sortedMarketIdsForActiveFilter(displaySnapshot().get());
      addFittedPara(
          ui,
          ids.size()
              + " "
              + label("sxb.ui.runtime.markets", "listed instruments")
              + "   "
              + marketSortText(marketSort)
              + (marketGroupByFaction
                  ? " / " + productLabel("sxb.ui.market.filter.faction", "Faction", "势力")
                  : "")
              + "   "
              + marketPerformancePeriodText(marketPerformancePeriod)
              + "   "
              + assetFilterText(assetFilter),
          WORKSTATION_INFO,
          3f);
    } else {
      addFittedPara(
          ui,
          label("sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          4f);
    }
    addWorkstationFeedback(ui);
  }

  /** 非交易工作区顶部摘要只显示该页面最关键的状态，不再复用通用交易票据。 */
  private void buildSecondaryWorkspaceHeader(
      WorkspaceId workspace, float x, float y, float width, float height) {
    TooltipMakerAPI ui = addWorkstationElement(x, y, width, height, false, false);
    if (!displaySnapshot().isPresent()) {
      ui.setParaSmallOrbitron();
      addFittedPara(
          ui, workspaceNavigationLabel(workspace).toUpperCase(Locale.ROOT), WORKSTATION_MUTED, 0f);
      ui.setParaFontDefault();
      addFittedPara(
          ui,
          label("sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          4f);
      addWorkstationFeedback(ui);
      return;
    }
    CommittedSnapshotV1 current = displaySnapshot().get();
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
  private void buildSecondaryWorkspaceContent(
      WorkspaceId workspace, float x, float width, float height) {
    clearPriceChartView();
    clearMarketScreenerView();
    clearReadOnlyDataView();
    if (workspace == WorkspaceId.COMPANY_RESEARCH) {
      ensureCompanyResearchSelection();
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
      CommittedSnapshotV1 current = displaySnapshot().orElse(null);
      ReadOnlyDataContentV1 content;
      if (current == null) {
        content =
            readOnlyUnavailableContent(
                label(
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
  private void buildSecondaryWorkspaceSide(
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
  private void addWorkstationFeedback(TooltipMakerAPI ui) {
    if (feedback != null && !feedback.isEmpty()) {
      addFittedPara(ui, feedback, feedbackError ? WORKSTATION_ACCENT : WORKSTATION_BUY, 4f);
    }
  }

  private void renderOrdersHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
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
        label("sxb.ui.nav.orders", "ORDER MANAGEMENT").toUpperCase(Locale.ROOT)
            + "  |  "
            + snapshot.activeOrders().size()
            + " "
            + label("sxb.ui.orders.active_count", "active")
            + "   "
            + snapshot.terminalOrders().size()
            + " "
            + label("sxb.ui.orders.history", "history")
            + "   "
            + label("sxb.ui.ticket.buy", "BUY")
            + " "
            + buys
            + "   "
            + label("sxb.ui.ticket.sell", "SELL")
            + " "
            + sells
            + "   "
            + snapshot.account().recentFills().size()
            + " "
            + label("sxb.ui.orders.fills", "fills"),
        WORKSTATION_INFO,
        2f);
    addFittedPara(
        ui,
        label("sxb.ui.runtime.reserved", "RESERVED")
            + " "
            + money(snapshot.account().orderReserved().minorUnits())
            + "   "
            + label("sxb.ui.runtime.cash_balance", "Cash balance")
            + " "
            + money(snapshot.account().cashFree().minorUnits())
            + "   "
            + label("sxb.ui.runtime.risk", "RISK")
            + " "
            + riskStateText(snapshot),
        riskStateColor(snapshot),
        2f);
  }

  private void renderAccountHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    CashTradingAccountReadViewV1 account = snapshot.account();
    long netAssets = accountNetAssetsMinorUnits(snapshot);
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        label("sxb.ui.nav.account", "PORTFOLIO & RISK").toUpperCase(Locale.ROOT)
            + "  |  "
            + label("sxb.ui.account.net_assets", "NET ASSETS")
            + "  "
            + (netAssets == Long.MIN_VALUE ? "-" : money(netAssets)),
        WORKSTATION_ACCENT,
        0f);
    addFittedPara(
        ui,
        label("sxb.ui.runtime.cash_balance", "Cash balance")
            + " "
            + money(account.cashFree().minorUnits())
            + "   "
            + label("sxb.ui.runtime.reserved", "RESERVED")
            + " "
            + money(account.orderReserved().minorUnits())
            + "   "
            + label("sxb.ui.runtime.position_value", "POSITION VALUE")
            + " "
            + money(snapshot.positionValueMinorUnits())
            + "   "
            + label("sxb.ui.runtime.available_to_withdraw", "WITHDRAWABLE")
            + " "
            + money(snapshot.availableToWithdrawMinorUnits())
            + "   "
            + label("sxb.ui.account.positions", "POSITIONS")
            + " "
            + snapshot.positionLots().size()
            + "   "
            + label("sxb.ui.orders.section", "WORKING ORDERS")
            + " "
            + snapshot.activeOrders().size()
            + "   "
            + label("sxb.ui.risk.dashboard", "RISK")
            + " "
            + riskStateText(snapshot),
        WORKSTATION_TEXT,
        2f);
  }

  private void renderCompanyHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    ui.setParaFontDefault();
    Optional<CompanyCatalogEntryV1> catalogCompany = selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      renderCatalogCompanyHeader(ui, catalogCompany.get());
      return;
    }
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(snapshot);
    if (!selected.isPresent()) {
      addFittedPara(
          ui,
          label("sxb.ui.company.not_available", "No listed company is selected."),
          WORKSTATION_ACCENT,
          4f);
      return;
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    addFittedPara(
        ui,
        label("sxb.ui.context.company_research", "COMPANY RESEARCH").toUpperCase(Locale.ROOT)
            + "  |  "
            + instrumentDisplayName(instrumentId),
        WORKSTATION_ACCENT,
        0f);
    ViewV1 sessionReturn = currentSessionReturnSummary(snapshot, instrumentId, selected.get());
    ViewV1 periodReturn = marketReturnSummary(snapshot, instrumentId, selected.get());
    addFittedPara(
        ui,
        label("sxb.ui.workstation.last", "LAST")
            + " "
            + priceText(selected.get().snapshot().cleanMark())
            + "   "
            + label("sxb.ui.company.session_change", "SESSION")
            + " "
            + marketReturnText(sessionReturn)
            + "   "
            + marketPerformancePeriodText(marketPerformancePeriod)
            + " "
            + marketReturnText(periodReturn)
            + "   "
            + label("sxb.ui.runtime.bid", "BID")
            + " "
            + priceText(selected.get().snapshot().bid())
            + "   "
            + label("sxb.ui.runtime.ask", "ASK")
            + " "
            + priceText(selected.get().snapshot().ask())
            + (company == null
                ? "   " + label("sxb.ui.company.not_available", "Company identity is unavailable.")
                : "   "
                    + label("sxb.ui.company.faction", "FACTION")
                    + " "
                    + factionDisplayName(company.identity().factionId())
                    + "   "
                    + label("sxb.ui.company.industry", "INDUSTRY")
                    + " "
                    + sectorDisplayName(company.identity().normalizedSector())
                    + "   "
                    + label("sxb.ui.company.lifecycle_status", "STATUS")
                    + " "
                    + companyLifecycleText(company.instrumentLifecycle())),
        marketChangeColor(snapshot, instrumentId, selected.get()),
        2f);
  }

  private void renderCatalogCompanyHeader(TooltipMakerAPI ui, CompanyCatalogEntryV1 entry) {
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        label("sxb.ui.context.company_research", "COMPANY RESEARCH").toUpperCase(Locale.ROOT)
            + "  |  "
            + catalogCompanyDisplayName(entry, localization.requestedLocale()),
        WORKSTATION_ACCENT,
        0f);
    addFittedPara(
        ui,
        productLabel("sxb.ui.company.faction", "FACTION", "势力")
            + " "
            + factionDisplayName(entry.factionId())
            + "   "
            + productLabel("sxb.ui.company.industry", "INDUSTRY", "行业")
            + " "
            + companyCategoryDisplayName(entry.categoryId())
            + "   "
            + productLabel("sxb.ui.company.lifecycle_status", "STATUS", "状态")
            + " "
            + catalogCompanyStatusText(entry),
        WORKSTATION_INFO,
        2f);
  }

  private void renderDiagnosticsHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    PersistenceStatusSummaryV1 status = safePersistenceStatus();
    ui.setParaSmallOrbitron();
    addFittedPara(
        ui,
        label("sxb.ui.nav.diagnostics", "SYSTEM DIAGNOSTICS").toUpperCase(Locale.ROOT),
        WORKSTATION_MUTED,
        0f);
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        label(
                status.writeAllowed()
                    ? "sxb.ui.diagnostic.overall.ok"
                    : "sxb.ui.diagnostic.overall.blocked",
                status.writeAllowed() ? "SYSTEM HEALTHY" : "SYSTEM BLOCKED")
            + " "
            + label("sxb.ui.runtime.generation", "GEN")
            + " "
            + shortId(snapshot.observation().generationId().value())
            + "   "
            + label("sxb.ui.runtime.markets", "MARKETS")
            + " "
            + snapshot.markets().size()
            + "   "
            + label("sxb.ui.orders.section", "ORDERS")
            + " "
            + snapshot.activeOrders().size()
            + "   "
            + label("sxb.ui.runtime.positions", "POSITIONS")
            + " "
            + snapshot.positionLots().size(),
        status.writeAllowed() ? WORKSTATION_INFO : WORKSTATION_ACCENT,
        2f);
  }

  /** 账户主区以持仓表为主，底部再显示有界的风险摘要，而不是把全部域拼接成一段文字。 */
  private void ensureCompanyResearchSelection() {
    String key = selectedCompanyResearchKey();
    if (key.equals(companyResearchSelectionKey)) {
      return;
    }
    companyResearchSelectionKey = key;
    companyResearchSection = CompanyResearchSectionV1.OVERVIEW;
    companyNewsPage = 0;
  }

  private String selectedCompanyResearchKey() {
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

  private CompanyResearchContentV1 companyResearchContent(
      CommittedSnapshotV1 snapshot, int viewportHeight) {
    Optional<CompanyCatalogEntryV1> catalogCompany = selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      return catalogCompanyContent(catalogCompany.get());
    }
    if (snapshot == null) {
      return companyUnavailableContent(
          label("sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."));
    }
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return companyUnavailableContent(
          label("sxb.ui.company.not_available", "No company is available."));
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 state = companyForInstrumentPresentation(instrumentId);
    if (state == null) {
      return companyUnavailableContent(
          label("sxb.ui.company.not_available", "Company identity is unavailable."));
    }
    switch (companyResearchSection) {
      case OPERATIONS_ASSETS:
        return companyOperationsContent(state, instrumentId, selected.get());
      case FINANCIALS:
        return companyFinancialsContent(instrumentId, selected.get());
      case OWNERSHIP:
        return companyOwnershipContent(state, instrumentId, selected.get());
      case NEWS:
        return companyNewsContent(selected.get(), viewportHeight);
      case OVERVIEW:
        return companyOverviewContent(state, selected.get());
      default:
        return companyUnavailableContent(
            label(
                "sxb.ui.company.section_unavailable",
                "No committed evidence is available for this section."));
    }
  }

  private CompanyResearchContentV1 catalogCompanyContent(CompanyCatalogEntryV1 entry) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    if (companyResearchSection != CompanyResearchSectionV1.OVERVIEW) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.SECTION,
              CompanyResearchContentV1.ToneV1.MUTED,
              label(
                      companyResearchSection.labelKey(),
                      companyResearchSectionFallback(companyResearchSection))
                  .toUpperCase(Locale.ROOT)));
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.MUTED,
              label(
                  "sxb.ui.company.section_unavailable",
                  "No committed evidence is available for this section.")));
      return companyResearchContent(blocks, null);
    }
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            productLabel("sxb.ui.company.catalog_profile", "CATALOG COMPANY PROFILE", "目录公司档案")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            productLabel("sxb.ui.company.structure", "STRUCTURE", "结构")
                + " "
                + productLabel("sxb.ui.company.catalog_candidate", "CATALOG CANDIDATE", "目录候选")
                + "   "
                + productLabel("sxb.ui.company.listed", "LISTING", "上市状态")
                + " "
                + catalogCompanyShortStatusText(entry)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.TEXT,
            productLabel("sxb.ui.company.faction", "FACTION", "势力")
                + " "
                + factionDisplayName(entry.factionId())
                + "   "
                + productLabel("sxb.ui.company.industry", "INDUSTRY", "行业")
                + " "
                + companyCategoryDisplayName(entry.categoryId())
                + "   "
                + productLabel("sxb.ui.company.catalog_state", "CATALOG STATE", "目录状态")
                + " "
                + catalogCompanyStatusText(entry)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.industry_supply", "INDUSTRY & PRIMARY SUPPLY")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.MUTED,
            label(
                "sxb.ui.company.supply_catalog_unavailable",
                "No live operating market exists in this save, so supplied goods cannot be resolved.")));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.MUTED,
            productLabel(
                "sxb.ui.company.catalog_unavailable",
                "This company is present in the catalog but has not become a listed instrument "
                    + "in the current save. Financial, equity, market and news data remain "
                    + "unavailable until the real lifecycle exists.",
                "该公司已在目录中登记，但当前存档尚未形成上市标的。真实生命周期成立前，财务、股本、" + "行情和资讯均不可用。")));
    return companyResearchContent(blocks, null);
  }

  private CompanyResearchContentV1 companyOverviewContent(
      CompanyLifecycleStateV1 state, FillStagedCommitMarketStateV1 market) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.profile", "COMPANY FUNDAMENTALS").toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            label("sxb.ui.company.structure", "STRUCTURE")
                + " "
                + companyStructureText(state.identity().aggregationKind())
                + "   "
                + label("sxb.ui.company.listed", "LISTING")
                + " "
                + (state.listed()
                    ? label("sxb.ui.company.listed_active", "ACTIVE")
                    : label("sxb.ui.company.listed_inactive", "NOT LISTED"))
                + "   "
                + label("sxb.ui.company.observation_windows", "VALID WINDOWS")
                + " "
                + state.validObservationWindows()
                + "   "
                + label("sxb.ui.company.coverage", "COVERAGE")
                + " "
                + BigDecimal.valueOf(state.coverage().ppm(), 4).stripTrailingZeros().toPlainString()
                + "%"));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.operating_metrics", "OPERATING METRICS")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.TEXT,
            companyOperatingMetricsText(state, market.snapshot().instrumentId(), market)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.current_drivers_title", "CURRENT OPERATING & VALUATION SIGNALS")
                .toUpperCase(Locale.ROOT)));
    blocks.add(companySignalBalanceBlock(market));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyFundamentalSummaryLine(market.snapshot().instrumentId(), market)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label(
                "sxb.ui.company.signal_balance_note",
                "Events use weighted pressure and valuation uses a 5 percent daily fundamental pull; "
                    + "operating result is already in the reference price.")));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.industry_supply", "INDUSTRY & PRIMARY SUPPLY")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyIndustrySupplyText(state, market.snapshot().instrumentId(), 8)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            state.blockers().isEmpty()
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.WARNING,
            companyObservationText(state)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.covered_markets", "MARKET FOOTPRINT").toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyMarketFootprintText(state, 8)));
    CompanyNewsFeedV1.FeedV1 feed = companyNewsFeed(market);
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.news_title", "PUBLIC NEWS").toUpperCase(Locale.ROOT)));
    if (feed.rows().isEmpty()) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.CAPTION,
              CompanyResearchContentV1.ToneV1.MUTED,
              label("sxb.ui.company.news_empty", "No recent public company news.")));
    } else {
      CompanyNewsFeedV1.PageV1 page = feed.page(0, 2);
      blocks.add(companyNewsTable(page.rows()));
      int remaining = page.totalRows() - page.rows().size();
      if (remaining > 0) {
        blocks.add(
            companyText(
                CompanyResearchContentV1.TextRoleV1.CAPTION,
                CompanyResearchContentV1.ToneV1.INFO,
                remaining
                    + " "
                    + label("sxb.ui.company.news_more", "more")
                    + "   "
                    + label("sxb.ui.company.tab.news", "News")));
      }
    }
    return companyResearchContent(blocks, null);
  }

  private CompanyResearchContentV1 companyOperationsContent(
      CompanyLifecycleStateV1 state, String instrumentId, FillStagedCommitMarketStateV1 market) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label(
                    CompanyResearchSectionV1.OPERATIONS_ASSETS.labelKey(),
                    companyResearchSectionFallback(CompanyResearchSectionV1.OPERATIONS_ASSETS))
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.TEXT,
            companyOperatingMetricsText(state, instrumentId, market)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.current_drivers_title", "CURRENT OPERATING & VALUATION SIGNALS")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyFundamentalSummaryLine(instrumentId, market)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.industry_supply", "INDUSTRY & PRIMARY SUPPLY")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyIndustrySupplyText(state, instrumentId, 12)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            state.blockers().isEmpty()
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.WARNING,
            companyObservationText(state)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.covered_markets", "MARKET FOOTPRINT").toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyMarketFootprintText(state, 8)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label(
                "sxb.ui.company.operations_note",
                "Model estimates linked to current market cap; not audited company accounts.")));
    return companyResearchContent(blocks, null);
  }

  private CompanyResearchContentV1 companyFinancialsContent(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label(CompanyResearchSectionV1.FINANCIALS.labelKey(), "Financials")
                .toUpperCase(Locale.ROOT)));
    Optional<CompanyResearchContentV1.TableBlockV1> table =
        companyFinancialTable(instrumentId, market);
    if (table.isPresent()) {
      blocks.add(table.get());
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.CAPTION,
              CompanyResearchContentV1.ToneV1.MUTED,
              label(
                  "sxb.ui.company.financials_note",
                  "Model estimates linked to current market cap; not audited statements.")));
    } else {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.MUTED,
              label(
                  "sxb.ui.company.section_unavailable",
                  "No committed evidence is available for this section.")));
    }
    return companyResearchContent(blocks, null);
  }

  private CompanyResearchContentV1 companyOwnershipContent(
      CompanyLifecycleStateV1 state, String instrumentId, FillStagedCommitMarketStateV1 market) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label(CompanyResearchSectionV1.OWNERSHIP.labelKey(), "Ownership & equity")
                .toUpperCase(Locale.ROOT)));
    String notAvailable = label("sxb.ui.company.not_available", "N/A");
    OptionalLong shares = frozenSharesOutstandingUnits();
    OptionalLong marketCap = companyMarketCapMinorUnits(instrumentId, market);
    List<CompanyResearchContentV1.RowV1> rows = new ArrayList<CompanyResearchContentV1.RowV1>();
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "total-shares",
            java.util.Arrays.asList(
                label("sxb.ui.company.total_shares", "Total shares"),
                shares.isPresent() ? sharesText(shares.getAsLong()) : notAvailable,
                shares.isPresent()
                    ? label("sxb.ui.company.frozen_at_start", "Frozen at start")
                    : label("sxb.ui.company.not_available", "N/A")),
            shares.isPresent()
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.MUTED));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "market-cap",
            java.util.Arrays.asList(
                label("sxb.ui.company.market_cap", "Market cap"),
                marketCap.isPresent() ? money(marketCap.getAsLong()) : notAvailable,
                label("sxb.ui.company.market_cap_coverage", "Current price x frozen shares")),
            marketCap.isPresent()
                ? CompanyResearchContentV1.ToneV1.TEXT
                : CompanyResearchContentV1.ToneV1.MUTED));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "free-float-shares",
            java.util.Arrays.asList(
                label("sxb.ui.company.free_float_shares", "Free-float shares"),
                label("sxb.ui.company.free_float_not_modeled", "Not modeled"),
                label("sxb.ui.company.holder_registry_unavailable", "No holder registry")),
            CompanyResearchContentV1.ToneV1.MUTED));
    blocks.add(
        companyTable(
            label("sxb.ui.company.equity_evidence", "EQUITY EVIDENCE"),
            java.util.Arrays.asList(
                companyColumn(
                    label("sxb.ui.company.financial_metric", "METRIC"),
                    0.40f,
                    130,
                    UiTextAlignment.LEFT),
                companyColumn(
                    label("sxb.ui.company.financial_value", "VALUE"),
                    0.24f,
                    80,
                    UiTextAlignment.RIGHT),
                companyColumn(
                    label("sxb.ui.company.financial_coverage", "EVIDENCE"),
                    0.36f,
                    140,
                    UiTextAlignment.LEFT)),
            rows));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label(
                "sxb.ui.company.ownership_model_note",
                "Total shares use the save-frozen issuance settings; free float and holder "
                    + "registry are not modeled.")));
    if (!state.coveredMarketIds().isEmpty()) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.INFO,
              label("sxb.ui.company.covered_markets", "COVERED MARKETS")
                  + " "
                  + state.coveredMarketIds().size()
                  + "   "
                  + label("sxb.ui.company.blockers", "BLOCKERS")
                  + " "
                  + companyBlockerSummary(state)));
    }
    return companyResearchContent(blocks, null);
  }

  private CompanyResearchContentV1 companyNewsContent(
      FillStagedCommitMarketStateV1 market, int viewportHeight) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label(CompanyResearchSectionV1.NEWS.labelKey(), "News").toUpperCase(Locale.ROOT)));
    blocks.add(companySignalBalanceBlock(market));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label(
                "sxb.ui.company.signal_balance_note",
                "Events use weighted pressure and valuation uses a 5 percent daily fundamental pull; "
                    + "operating result is already in the reference price.")));
    blocks.add(companyFundamentalDriversTable(market.snapshot().instrumentId(), market));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.news_events_title", "PUBLIC EVENTS").toUpperCase(Locale.ROOT)));
    CompanyNewsFeedV1.FeedV1 feed = companyNewsFeed(market);
    if (feed.rows().isEmpty()) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.MUTED,
              label("sxb.ui.company.news_empty", "No recent public company news.")));
      return companyResearchContent(blocks, null);
    }
    int pageSize = CompanyResearchViewV1.newsPageCapacity(viewportHeight);
    CompanyNewsFeedV1.PageV1 page = feed.page(companyNewsPage, pageSize);
    companyNewsPage = page.pageIndex();
    blocks.add(companyNewsTable(page.rows()));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label(
                "sxb.ui.company.news_pressure_note",
                "Public-event pressure is weighted across sources and excludes valuation pull.")));
    int remaining = page.totalRows() - page.pageIndex() * pageSize - page.rows().size();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            label("sxb.ui.company.news_page", "Page")
                + " "
                + (page.pageIndex() + 1)
                + "/"
                + page.pageCount()
                + "   "
                + page.totalRows()
                + " "
                + label("sxb.ui.company.news_total", "events")
                + (remaining > 0
                    ? "   " + remaining + " " + label("sxb.ui.company.news_more", "more")
                    : "")));
    CompanyResearchContentV1.PagerV1 pager =
        page.pageCount() <= 1
            ? null
            : new CompanyResearchContentV1.PagerV1(
                label("sxb.ui.company.news_page", "Page")
                    + " "
                    + (page.pageIndex() + 1)
                    + "/"
                    + page.pageCount(),
                label("sxb.ui.company.news_previous", "Previous"),
                label("sxb.ui.company.news_next", "Next"),
                page.hasPrevious(),
                page.hasNext(),
                () -> {
                  if (page.hasPrevious()) {
                    companyNewsPage = page.pageIndex() - 1;
                    workstationRebuildPending = nativeWorkstation;
                  }
                },
                () -> {
                  if (page.hasNext()) {
                    companyNewsPage = page.pageIndex() + 1;
                    workstationRebuildPending = nativeWorkstation;
                  }
                });
    return companyResearchContent(blocks, pager);
  }

  private Optional<CompanyResearchContentV1.TableBlockV1> companyFinancialTable(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financialOptional =
        companyFinancialForDisplay(instrumentId, market);
    if (!financialOptional.isPresent()) {
      return Optional.empty();
    }
    CompanyFinancialProjectionReadViewV1 financial = financialOptional.get();
    Optional<IndustryDisruptionProjectionV1> disruption =
        Optional.ofNullable(companyDisruptionProjectionByInstrument.get(instrumentId));
    Optional<CompanyValuationGapReadViewV1> valuationGap =
        companyValuationGapForDisplay(instrumentId, market);
    String notAvailable = label("sxb.ui.company.not_available", "N/A");
    long operatingResult = financial.operatingResultMinorUnits().orElse(Long.MIN_VALUE);
    CompanyResearchContentV1.ToneV1 resultTone =
        operatingResult == Long.MIN_VALUE
            ? CompanyResearchContentV1.ToneV1.MUTED
            : operatingResult < 0L
                ? CompanyResearchContentV1.ToneV1.NEGATIVE
                : CompanyResearchContentV1.ToneV1.POSITIVE;
    String scaleSuffix =
        financial.marketCapScaled()
            ? " · " + label("sxb.ui.company.market_cap_scale_short", "Market-cap model")
            : "";
    List<CompanyResearchContentV1.RowV1> rows = new ArrayList<CompanyResearchContentV1.RowV1>();
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "market-cap",
            java.util.Arrays.asList(
                label("sxb.ui.company.market_cap", "Market cap"),
                financial.marketCapMinorUnits().isPresent()
                    ? money(financial.marketCapMinorUnits().getAsLong())
                    : notAvailable,
                label("sxb.ui.company.market_cap_coverage", "Current price x frozen shares")),
            financial.marketCapMinorUnits().isPresent()
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.MUTED));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "asset-base",
            java.util.Arrays.asList(
                label("sxb.ui.company.asset_size_estimate", "Company assets (est.)"),
                financial.assetBaseMinorUnits().isPresent()
                    ? money(financial.assetBaseMinorUnits().getAsLong())
                    : notAvailable,
                label("sxb.ui.company.asset_model_coverage", "60% of market cap")),
            financial.assetBaseMinorUnits().isPresent()
                ? CompanyResearchContentV1.ToneV1.TEXT
                : CompanyResearchContentV1.ToneV1.MUTED));
    if (valuationGap.isPresent()) {
      CompanyValuationGapReadViewV1 gap = valuationGap.get();
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  valuationPercentText(gap.valuationGapPpm()),
                  label("sxb.ui.company.fundamental_reference", "Fundamental reference")
                      + " "
                      + priceText(gap.fundamentalReferencePrice())
                      + " · "
                      + label("sxb.ui.company.day_convergence", "1-day pull")
                      + " "
                      + valuationPercentText(gap.oneDayConvergenceMovePpm())),
              companyDirectionTone(gap.valuationGapPpm())));
    } else {
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  notAvailable,
                  label(
                      "sxb.ui.company.signal_balance_valuation_unavailable",
                      "Valuation unavailable")),
              CompanyResearchContentV1.ToneV1.MUTED));
    }
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "income",
            java.util.Arrays.asList(
                label("sxb.ui.company.income", "Operating income"),
                financialMetricText(financial.income()),
                financialCoverageText(financial.income()) + scaleSuffix),
            CompanyResearchContentV1.ToneV1.INFO));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "upkeep",
            java.util.Arrays.asList(
                label("sxb.ui.company.upkeep", "Operating upkeep"),
                financialMetricText(financial.upkeep()),
                financialCoverageText(financial.upkeep())
                    + (financial.marketCapScaled()
                        ? " · " + label("sxb.ui.company.scaled_with_income", "Scaled with income")
                        : "")),
            CompanyResearchContentV1.ToneV1.TEXT));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "operating-result",
            java.util.Arrays.asList(
                label("sxb.ui.company.operating_result", "Operating result"),
                operatingResult == Long.MIN_VALUE ? notAvailable : signedMoney(operatingResult),
                label(
                    "sxb.ui.company.financial_result_coverage",
                    "Income and upkeep must both be complete")),
            resultTone));
    if (disruption.isPresent() && disruption.get().facilityCount() > 0) {
      IndustryDisruptionProjectionV1 exposure = disruption.get();
      String coverage =
          exposure.completeFacilityCount()
              + "/"
              + exposure.facilityCount()
              + " "
              + label("sxb.ui.company.disruption_facilities", "facilities")
              + scaleSuffix;
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-remaining",
              java.util.Arrays.asList(
                  label("sxb.ui.company.disruption_remaining", "Remaining disruption loss"),
                  disruptionMetricText(
                      financial.scaledCurrentRemainingLossMinorUnits(),
                      exposure.allCurrentRemainingLossKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-1d",
              java.util.Arrays.asList(
                  label("sxb.ui.company.disruption_one_day", "1-day disruption exposure"),
                  disruptionMetricText(
                      financial.scaledOneDayIncomeLossMinorUnits(),
                      exposure.allScenariosKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-60d",
              java.util.Arrays.asList(
                  label("sxb.ui.company.disruption_sixty_day", "60-day disruption exposure"),
                  disruptionMetricText(
                      financial.scaledSixtyDayIncomeLossMinorUnits(),
                      exposure.allScenariosKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-120d",
              java.util.Arrays.asList(
                  label("sxb.ui.company.disruption_one_twenty_day", "120-day disruption exposure"),
                  disruptionMetricText(
                      financial.scaledOneHundredTwentyDayIncomeLossMinorUnits(),
                      exposure.allScenariosKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-permanent",
              java.util.Arrays.asList(
                  label("sxb.ui.company.disruption_permanent_damage", "Permanent damage"),
                  disruptionMetricText(
                      financial.scaledPermanentDamageMinorUnits(),
                      exposure.allPermanentDamageKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-restart",
              java.util.Arrays.asList(
                  label("sxb.ui.company.disruption_restart_cost", "Restart cost"),
                  disruptionMetricText(
                      financial.scaledRestartCostMinorUnits(),
                      exposure.allRestartCostKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
    }
    return Optional.of(
        companyTable(
            label("sxb.ui.company.financials_title", "FINANCIALS / MARKET-CAP MODEL ESTIMATE"),
            java.util.Arrays.asList(
                companyColumn(
                    label("sxb.ui.company.financial_metric", "METRIC"),
                    0.34f,
                    110,
                    UiTextAlignment.LEFT),
                companyColumn(
                    label("sxb.ui.company.financial_value", "VALUE"),
                    0.28f,
                    90,
                    UiTextAlignment.RIGHT),
                companyColumn(
                    label("sxb.ui.company.financial_coverage", "EVIDENCE"),
                    0.38f,
                    150,
                    UiTextAlignment.LEFT)),
            rows));
  }

  private CompanyResearchContentV1.TableBlockV1 companyNewsTable(
      List<CompanyNewsFeedV1.RowV1> feedRows) {
    List<CompanyResearchContentV1.RowV1> rows =
        new ArrayList<CompanyResearchContentV1.RowV1>(feedRows.size());
    for (CompanyNewsFeedV1.RowV1 feedRow : feedRows) {
      if (feedRow.kind() == CompanyNewsFeedV1.RowV1.KindV1.CURRENT_CONDITION) {
        Optional<PublicMarketSignalV1> signal = feedRow.signal();
        long pressure =
            signal.isPresent()
                ? signal.get().effectivePressureDeltaBps().minorUnits()
                : Long.MIN_VALUE;
        rows.add(
            new CompanyResearchContentV1.RowV1(
                "condition-" + feedRow.day() + "-" + feedRow.marketName(),
                java.util.Arrays.asList(
                    StarsectorCampaignTime.gameDate(feedRow.day()),
                    signal.isPresent()
                        ? companySignalDirectionText(pressure)
                        : label("sxb.ui.company.news_unavailable_direction", "Unavailable"),
                    feedRow.eventText(),
                    signal.isPresent() ? archivedSignalPressureText(pressure) : "-",
                    feedRow.marketName()),
                signal.isPresent()
                    ? companyDirectionTone(pressure)
                    : CompanyResearchContentV1.ToneV1.MUTED));
        continue;
      }
      if (feedRow.kind() == CompanyNewsFeedV1.RowV1.KindV1.ARCHIVED_SIGNAL) {
        CompanyNewsArchiveEntryV1 entry = feedRow.archiveEntry().get();
        long pressure = entry.effectivePressureDeltaBps().getAsLong();
        String marketName =
            entry.marketId().isPresent()
                ? economyMarketName(entry.marketId().get())
                : label("sxb.ui.company.market_name_unavailable", "Market details unavailable");
        rows.add(
            new CompanyResearchContentV1.RowV1(
                "archive-" + entry.entryId(),
                java.util.Arrays.asList(
                    StarsectorCampaignTime.gameDate(entry.gameDay()),
                    companySignalDirectionText(pressure),
                    companySignalKindText(entry.signalKind().get()),
                    archivedSignalPressureText(pressure),
                    marketName),
                companyDirectionTone(pressure)));
        continue;
      }
      if (feedRow.kind() == CompanyNewsFeedV1.RowV1.KindV1.LIFECYCLE_EVENT) {
        CompanyNewsArchiveEntryV1 entry = feedRow.archiveEntry().get();
        rows.add(
            new CompanyResearchContentV1.RowV1(
                "archive-" + entry.entryId(),
                java.util.Arrays.asList(
                    StarsectorCampaignTime.gameDate(entry.gameDay()),
                    "-",
                    companyLifecycleNewsText(entry.lifecycleReason().get()),
                    "-",
                    label("sxb.ui.company.news_corporate", "Corporate")),
                CompanyResearchContentV1.ToneV1.INFO));
        continue;
      }
      PublicMarketSignalV1 signal = feedRow.signal().get();
      long pressure = signal.effectivePressureDeltaBps().minorUnits();
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "signal-" + signal.sourceHash(),
              java.util.Arrays.asList(
                  StarsectorCampaignTime.gameDate(feedRow.day()),
                  companySignalDirectionText(pressure),
                  companySignalKindText(signal.kind()),
                  companySignalPressureText(signal),
                  feedRow.marketName()),
              companyDirectionTone(pressure)));
    }
    return companyTable(
        "",
        java.util.Arrays.asList(
            companyColumn(
                label("sxb.ui.company.news_day", "DATE"), 0.14f, 70, UiTextAlignment.LEFT),
            companyColumn(
                label("sxb.ui.company.news_direction", "BIAS"), 0.12f, 64, UiTextAlignment.LEFT),
            companyColumn(
                label("sxb.ui.company.news_type", "EVENT"), 0.28f, 120, UiTextAlignment.LEFT),
            companyColumn(
                label("sxb.ui.company.news_pressure", "EFFECTIVE PRESSURE"),
                0.16f,
                82,
                UiTextAlignment.RIGHT),
            companyColumn(
                label("sxb.ui.company.news_market", "MARKET"), 0.30f, 150, UiTextAlignment.LEFT)),
        rows);
  }

  private CompanyResearchContentV1 companyUnavailableContent(String message) {
    return companyResearchContent(
        java.util.Arrays.<CompanyResearchContentV1.BlockV1>asList(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                label(
                        companyResearchSection.labelKey(),
                        companyResearchSectionFallback(companyResearchSection))
                    .toUpperCase(Locale.ROOT)),
            companyText(
                CompanyResearchContentV1.TextRoleV1.BODY,
                CompanyResearchContentV1.ToneV1.MUTED,
                message)),
        null);
  }

  private CompanyResearchContentV1 companyResearchContent(
      List<CompanyResearchContentV1.BlockV1> blocks, CompanyResearchContentV1.PagerV1 pager) {
    List<String> labels = new ArrayList<String>();
    for (CompanyResearchSectionV1 section : CompanyResearchSectionV1.ordered()) {
      labels.add(label(section.labelKey(), companyResearchSectionFallback(section)));
    }
    return new CompanyResearchContentV1(labels, companyResearchSection.index(), blocks, pager);
  }

  private static CompanyResearchContentV1.TextBlockV1 companyText(
      CompanyResearchContentV1.TextRoleV1 role, CompanyResearchContentV1.ToneV1 tone, String text) {
    return CompanyResearchContentV1.text(role, tone, text);
  }

  private static CompanyResearchContentV1.ColumnV1 companyColumn(
      String header, float weight, int minimumWidth, UiTextAlignment alignment) {
    return new CompanyResearchContentV1.ColumnV1(header, weight, minimumWidth, alignment);
  }

  private static CompanyResearchContentV1.TableBlockV1 companyTable(
      String title,
      List<CompanyResearchContentV1.ColumnV1> columns,
      List<CompanyResearchContentV1.RowV1> rows) {
    return CompanyResearchContentV1.table(title, columns, rows);
  }

  private CompanyResearchContentV1.SignalBalanceBlockV1 companySignalBalanceBlock(
      FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1.SignalBalanceV1> balanceOptional =
        companySignalBalanceForDisplay(market);
    long bullishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bullishWeightRaw() : 0L;
    long bearishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bearishWeightRaw() : 0L;
    return CompanyResearchContentV1.signalBalance(bullishWeight, bearishWeight);
  }

  private TradingFormContentV1.SignalBalanceBlockV1 tradingSignalBalanceBlock(
      FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1.SignalBalanceV1> balanceOptional =
        companySignalBalanceForDisplay(market);
    long bullishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bullishWeightRaw() : 0L;
    long bearishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bearishWeightRaw() : 0L;
    return TradingFormContentV1.signalBalance(bullishWeight, bearishWeight);
  }

  private Optional<CompanyValuationReadViewV1.SignalBalanceV1> companySignalBalanceForDisplay(
      FillStagedCommitMarketStateV1 market) {
    String instrumentId = market.snapshot().instrumentId();
    return companyValuationForDisplay(instrumentId, market)
        .map(CompanyValuationReadViewV1::signalBalance);
  }

  private CompanyResearchContentV1.TableBlockV1 companyFundamentalDriversTable(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuation =
        companyValuationGapForDisplay(instrumentId, market);
    String notAvailable = label("sxb.ui.company.not_available", "N/A");
    List<CompanyResearchContentV1.RowV1> rows = new ArrayList<CompanyResearchContentV1.RowV1>();

    OptionalLong operatingResult =
        financial.isPresent() ? financial.get().operatingResultMinorUnits() : OptionalLong.empty();
    if (operatingResult.isPresent()) {
      CompanyFinancialProjectionReadViewV1 value = financial.get();
      long result = operatingResult.getAsLong();
      String coverage =
          value.income().presentSourceCount()
              + "/"
              + value.income().sourceCount()
              + " "
              + label("sxb.ui.company.sources", "sources");
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "operating-flash",
              java.util.Arrays.asList(
                  label("sxb.ui.company.operating_flash", "Operating flash"),
                  companySignalDirectionText(result),
                  signedMoney(result),
                  label("sxb.ui.company.income", "Operating income")
                      + " "
                      + financialMetricText(value.income())
                      + " · "
                      + label("sxb.ui.company.upkeep", "Operating upkeep")
                      + " "
                      + financialMetricText(value.upkeep())
                      + " · "
                      + coverage),
              companyDirectionTone(result)));
    } else {
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "operating-flash",
              java.util.Arrays.asList(
                  label("sxb.ui.company.operating_flash", "Operating flash"),
                  label("sxb.ui.company.news_unavailable_direction", "Unavailable"),
                  notAvailable,
                  label(
                      "sxb.ui.company.operating_incomplete",
                      "Income or upkeep coverage is incomplete; operating direction is "
                          + "unavailable.")),
              CompanyResearchContentV1.ToneV1.MUTED));
    }

    if (valuation.isPresent()) {
      CompanyValuationGapReadViewV1 gap = valuation.get();
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  companySignalDirectionText(gap.valuationGapPpm()),
                  valuationPercentText(gap.valuationGapPpm()),
                  label("sxb.ui.company.fundamental_reference", "Fundamental reference")
                      + " "
                      + priceText(gap.fundamentalReferencePrice())
                      + " · "
                      + label("sxb.ui.company.day_convergence", "1-day pull")
                      + " "
                      + valuationPercentText(gap.oneDayConvergenceMovePpm())),
              companyDirectionTone(gap.valuationGapPpm())));
    } else {
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  label("sxb.ui.company.news_unavailable_direction", "Unavailable"),
                  notAvailable,
                  label(
                      "sxb.ui.company.signal_balance_valuation_unavailable",
                      "Valuation unavailable")),
              CompanyResearchContentV1.ToneV1.MUTED));
    }

    return companyTable(
        label("sxb.ui.company.current_drivers_title", "CURRENT OPERATING & VALUATION SIGNALS"),
        java.util.Arrays.asList(
            companyColumn(
                label("sxb.ui.company.news_type", "EVENT"), 0.16f, 72, UiTextAlignment.LEFT),
            companyColumn(
                label("sxb.ui.company.news_direction", "BIAS"), 0.12f, 60, UiTextAlignment.LEFT),
            companyColumn(
                label("sxb.ui.company.financial_value", "VALUE"), 0.20f, 90, UiTextAlignment.RIGHT),
            companyColumn(
                label("sxb.ui.company.financial_coverage", "EVIDENCE"),
                0.52f,
                200,
                UiTextAlignment.LEFT)),
        rows);
  }

  private String companyFundamentalSummaryLine(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuation =
        companyValuationGapForDisplay(instrumentId, market);
    OptionalLong operatingResult =
        financial.isPresent() ? financial.get().operatingResultMinorUnits() : OptionalLong.empty();
    String operating =
        label("sxb.ui.company.operating_flash", "Operating flash")
            + " "
            + (operatingResult.isPresent()
                ? companySignalDirectionText(operatingResult.getAsLong())
                    + " ("
                    + signedMoney(operatingResult.getAsLong())
                    + ")"
                : label("sxb.ui.company.news_unavailable_direction", "Unavailable"));
    String valuationText =
        label("sxb.ui.company.valuation_signal", "Valuation gap")
            + " "
            + (valuation.isPresent()
                ? companySignalDirectionText(valuation.get().valuationGapPpm())
                    + " ("
                    + valuationPercentText(valuation.get().valuationGapPpm())
                    + ", "
                    + label("sxb.ui.company.fundamental_reference", "Fundamental reference")
                    + " "
                    + priceText(valuation.get().fundamentalReferencePrice())
                    + ", "
                    + label("sxb.ui.company.day_convergence", "1-day pull")
                    + " "
                    + valuationPercentText(valuation.get().oneDayConvergenceMovePpm())
                    + ")"
                : label("sxb.ui.company.news_unavailable_direction", "Unavailable"));
    return operating + "   " + valuationText;
  }

  private String companyFundamentalCompactLine(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuation =
        companyValuationGapForDisplay(instrumentId, market);
    OptionalLong operatingResult =
        financial.isPresent() ? financial.get().operatingResultMinorUnits() : OptionalLong.empty();
    return label("sxb.ui.company.operating_flash", "Operating flash")
        + " "
        + (operatingResult.isPresent()
            ? companySignalDirectionText(operatingResult.getAsLong())
                + " "
                + signedMoney(operatingResult.getAsLong())
            : label("sxb.ui.company.news_unavailable_direction", "Unavailable"))
        + "   "
        + label("sxb.ui.company.valuation_signal", "Valuation gap")
        + " "
        + (valuation.isPresent()
            ? companySignalDirectionText(valuation.get().valuationGapPpm())
                + " "
                + valuationPercentText(valuation.get().valuationGapPpm())
            : label("sxb.ui.company.news_unavailable_direction", "Unavailable"));
  }

  private Optional<CompanyValuationReadViewV1> companyValuationForDisplay(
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

  private Optional<CompanyValuationGapReadViewV1> companyValuationGapForDisplay(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1> valuation =
        companyValuationForDisplay(instrumentId, market);
    return valuation.isPresent()
        ? valuation.get().valuationGap()
        : Optional.<CompanyValuationGapReadViewV1>empty();
  }

  private void clearCompanyValuationCache() {
    companyValuationSnapshot = null;
    companyValuationRuntime = null;
    companyValuationInstrumentId = null;
    companyValuationCurrentPrice = null;
    companyValuationCache = Optional.empty();
  }

  private String companySignalDirectionText(long signedModelValue) {
    if (signedModelValue > 0L) {
      return label("sxb.ui.company.news_bullish", "Bullish");
    }
    if (signedModelValue < 0L) {
      return label("sxb.ui.company.news_bearish", "Bearish");
    }
    return label("sxb.ui.company.news_neutral", "Neutral");
  }

  private CompanyResearchContentV1.ToneV1 companyDirectionTone(long signedModelValue) {
    if (signedModelValue > 0L) {
      return CompanyResearchContentV1.ToneV1.POSITIVE;
    }
    if (signedModelValue < 0L) {
      return CompanyResearchContentV1.ToneV1.NEGATIVE;
    }
    return CompanyResearchContentV1.ToneV1.MUTED;
  }

  private String valuationPercentText(long valuationPpm) {
    BigDecimal percent = BigDecimal.valueOf(valuationPpm, 4).stripTrailingZeros();
    String sign = percent.signum() > 0 ? "+" : "";
    return sign + percent.toPlainString() + "%";
  }

  private String companyOperatingMetricsText(
      CompanyLifecycleStateV1 state, String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        companyFinancialForDisplay(instrumentId, market);
    String notAvailable = label("sxb.ui.company.not_available", "N/A");
    String marketCap =
        financial.isPresent() && financial.get().marketCapMinorUnits().isPresent()
            ? money(financial.get().marketCapMinorUnits().getAsLong())
            : companyMarketCapText(instrumentId, market);
    String assetEstimate =
        financial.isPresent() && financial.get().assetBaseMinorUnits().isPresent()
            ? money(financial.get().assetBaseMinorUnits().getAsLong())
            : notAvailable;
    String monthlyIncome =
        financial.isPresent() ? financialMetricText(financial.get().income()) : notAvailable;
    return label("sxb.ui.company.market_cap", "Market cap")
        + " "
        + marketCap
        + "   "
        + label("sxb.ui.company.asset_proxy", "Company assets (est.)")
        + " "
        + assetEstimate
        + "   "
        + label("sxb.ui.company.economic_flow", "Monthly operating income (est.)")
        + " "
        + monthlyIncome
        + "   "
        + label("sxb.ui.company.covered_markets", "Covered markets")
        + " "
        + state.coveredMarketIds().size();
  }

  private String companyObservationText(CompanyLifecycleStateV1 state) {
    return label("sxb.ui.company.last_observation", "LAST OBSERVATION")
        + " "
        + (state.lastValidObservationGameDay() < 0L
            ? label("sxb.ui.company.not_available", "N/A")
            : label("sxb.ui.company.game_day", "Game date")
                + " "
                + StarsectorCampaignTime.gameDate(state.lastValidObservationGameDay()))
        + "   "
        + label("sxb.ui.company.blockers", "BLOCKERS")
        + " "
        + companyBlockerSummary(state);
  }

  private void buildReadOnlyDataView(float width, float height, ReadOnlyDataContentV1 content) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    readOnlyDataWidth = viewWidth;
    readOnlyDataView = new ReadOnlyDataViewV1(viewWidth, viewHeight, content, true);
    readOnlyDataUiRoot = new UiRoot(readOnlyDataView);
    for (UiNode target : readOnlyDataView.focusTargets()) {
      readOnlyDataUiRoot.registerFocusTarget(target);
    }
    readOnlyDataLayoutDirty = true;
  }

  private void buildStaleInspectorView(float width, float height, CommittedSnapshotV1 snapshot) {
    clearTradingInspectorView();
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    staleInspectorWidth = viewWidth;
    staleInspectorView =
        new ReadOnlyDataViewV1(viewWidth, viewHeight, staleInspectorContent(snapshot));
    staleInspectorUiRoot = new UiRoot(staleInspectorView);
    for (UiNode target : staleInspectorView.focusTargets()) {
      staleInspectorUiRoot.registerFocusTarget(target);
    }
    staleInspectorLayoutDirty = true;
  }

  private void buildTradingPanelView(
      float width, float height, TradingFormContentV1 content, int padding, int gap) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    TradingPanelViewV1 view = new TradingPanelViewV1(viewWidth, viewHeight, content, padding, gap);
    installTradingInspectorView(viewWidth, view, view.focusTargets());
  }

  private void buildTradingTicketView(
      float width, float height, TradingTicketViewV1.Content content) {
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    TradingTicketViewV1 view = new TradingTicketViewV1(viewWidth, viewHeight, content);
    activeTradingTicketView = view;
    installTradingInspectorView(viewWidth, view, view.focusTargets());
  }

  private void installTradingInspectorView(int viewWidth, UiNode view, List<UiNode> focusTargets) {
    clearStaleInspectorView();
    tradingInspectorWidth = viewWidth;
    tradingInspectorView = view;
    tradingInspectorUiRoot = new UiRoot(view);
    for (UiNode target : focusTargets) {
      tradingInspectorUiRoot.registerFocusTarget(target);
    }
    tradingInspectorLayoutDirty = true;
  }

  private void clearReadOnlyDataView() {
    readOnlyDataUiRoot = null;
    readOnlyDataView = null;
    readOnlyDataLayoutDirty = false;
    readOnlyDataWidth = 0f;
  }

  private void clearStaleInspectorView() {
    staleInspectorUiRoot = null;
    staleInspectorView = null;
    staleInspectorLayoutDirty = false;
    staleInspectorWidth = 0f;
  }

  private void clearTradingInspectorView() {
    tradingInspectorUiRoot = null;
    tradingInspectorView = null;
    activeTradingTicketView = null;
    tradingInspectorLayoutDirty = false;
    tradingInspectorWidth = 0f;
    workstationInspectorPortholeBounds = UiRect.EMPTY;
    workstationInspectorPortholeWorkspace = null;
  }

  private ReadOnlyDataContentV1 readOnlyUnavailableContent(String message) {
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        Collections.<ReadOnlyDataContentV1.BlockV1>singletonList(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.BODY,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                message)),
        null);
  }

  private ReadOnlyDataContentV1 ordersPageContent(CommittedSnapshotV1 snapshot) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    List<ReadOnlyDataContentV1.ActionV1> toolbar = new ArrayList<ReadOnlyDataContentV1.ActionV1>();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            (terminalOrderHistory
                    ? label("sxb.ui.orders.history_title", "ORDER HISTORY")
                    : label("sxb.ui.orders.section", "WORKING ORDERS"))
                .toUpperCase(Locale.ROOT)));
    toolbar.add(
        readOnlyAction(
            "order-view",
            label("sxb.ui.orders.view", "VIEW")
                + ": "
                + (terminalOrderHistory
                    ? label("sxb.ui.orders.history", "HISTORY")
                    : label("sxb.ui.orders.active", "ACTIVE"))
                + "  >",
            true,
            terminalOrderHistory,
            () -> buttonPressed(OPTION_ORDER_HISTORY_TOGGLE)));
    if (!terminalOrderHistory) {
      toolbar.add(
          readOnlyAction(
              "order-filter",
              label("sxb.ui.orders.filter", "FILTER") + ": " + orderFilterText() + "  >",
              true,
              orderFilter != OrderFilter.ALL,
              () -> buttonPressed(OPTION_ORDER_FILTER_CYCLE)));
    }
    List<OrderReadViewV1> filtered = filteredOrders(snapshot);
    ensureSelectedOrder(snapshot, filtered);
    List<OrderReadViewV1> visible = filtered;
    if (visible.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              terminalOrderHistory
                  ? label("sxb.ui.orders.history_empty", "No terminal orders are available.")
                  : label(
                      "sxb.ui.orders.filter_empty",
                      "No working orders match this status filter.")));
    } else {
      List<ReadOnlyDataContentV1.ColumnV1> columns =
          java.util.Arrays.asList(
              readOnlyColumn(label("sxb.ui.ticket.side", "SIDE"), 0.08f, 52, UiTextAlignment.LEFT),
              readOnlyColumn(label("sxb.ui.orders.limit", "TYPE"), 0.12f, 66, UiTextAlignment.LEFT),
              readOnlyColumn(
                  label("sxb.ui.account.company", "COMPANY"), 0.34f, 180, UiTextAlignment.LEFT),
              readOnlyColumn(
                  label("sxb.ui.orders.quantity", "QTY"), 0.13f, 80, UiTextAlignment.RIGHT),
              readOnlyColumn(
                  label("sxb.ui.orders.trigger", "PRICE"), 0.13f, 80, UiTextAlignment.RIGHT),
              readOnlyColumn(
                  label("sxb.ui.company.lifecycle_status", "STATUS"),
                  0.20f,
                  110,
                  UiTextAlignment.LEFT));
      List<ReadOnlyDataContentV1.RowV1> rows =
          new ArrayList<ReadOnlyDataContentV1.RowV1>(visible.size());
      for (OrderReadViewV1 view : visible) {
        OrderV2 order = view.order();
        String priceText =
            order.limitPrice().isPresent()
                ? priceText(order.limitPrice().get())
                : order.triggerPrice().isPresent()
                    ? priceText(order.triggerPrice().get())
                    : label("sxb.ui.orders.market", "MKT");
        ReadOnlyDataContentV1.ToneV1 tone =
            order.status().isTerminal()
                ? ReadOnlyDataContentV1.ToneV1.MUTED
                : order.side() == OrderSide.SELL
                    ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                    : ReadOnlyDataContentV1.ToneV1.POSITIVE;
        rows.add(
            new ReadOnlyDataContentV1.RowV1(
                order.orderId(),
                java.util.Arrays.asList(
                    sideText(order.side()),
                    orderTypeText(order.orderType()) + orderExecutionSuffix(order),
                    instrumentDisplayName(order.instrumentId()),
                    order.remainingQuantity().units() + "/" + order.requestedQuantity().units(),
                    priceText,
                    orderStatusText(order.status())),
                tone));
      }
      blocks.add(
          readOnlyTable(
              "",
              columns,
              rows,
              selectedOrderId,
              (row, index) -> buttonPressed(OPTION_SELECT_ORDER_PREFIX + row.rowId())));
    }
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(), 0, null, toolbar, blocks, null);
  }

  private ReadOnlyDataContentV1 accountPageContent(
      CommittedSnapshotV1 snapshot, int viewportHeight) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            label("sxb.ui.account.positions", "POSITIONS").toUpperCase(Locale.ROOT)));
    AccountUnrealizedPnlReadViewV1 pnlSummary = accountUnrealizedPnlSummary(snapshot);
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            accountUnrealizedPnlTone(pnlSummary),
            accountUnrealizedPnlSummaryText(pnlSummary)));
    List<ReadOnlyDataContentV1.RowV1> positionRows = accountPositionRows(pnlSummary);
    if (positionRows.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              label("sxb.ui.account.no_positions", "No open positions.")));
    } else {
      blocks.add(readOnlyTable("", accountPositionColumns(), positionRows, "", null));
    }
    appendAccountRiskBlocks(blocks, snapshot);
    ReadOnlyDataContentV1 activity = accountActivityContent(snapshot, viewportHeight);
    blocks.addAll(activity.blocks());
    return new ReadOnlyDataContentV1(
        activity.tabLabels(),
        activity.selectedTabIndex(),
        activity.tabListener(),
        activity.toolbarActions(),
        blocks,
        activity.pager());
  }

  private ReadOnlyDataContentV1 accountActivityContent(
      CommittedSnapshotV1 snapshot, int viewportHeight) {
    AccountActivityMode[] modes = {
      AccountActivityMode.LEDGER, AccountActivityMode.FILLS, AccountActivityMode.RISK
    };
    List<String> labels = new ArrayList<String>(modes.length);
    int selectedIndex = 0;
    for (int index = 0; index < modes.length; index++) {
      labels.add(accountActivityModeText(modes[index]));
      if (modes[index] == accountActivityMode) {
        selectedIndex = index;
      }
    }
    int capacity = accountActivityCapacity(viewportHeight);
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    int itemCount;
    if (accountActivityMode == AccountActivityMode.LEDGER) {
      itemCount = snapshot.account().recentLedgerEvents().size();
      if (itemCount == 0) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.BODY,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                label("sxb.ui.account.activity.no_ledger", "No committed account movements.")));
      } else {
        for (AccountLedgerEventV1 event :
            TradingListWindowV1.page(
                snapshot.account().recentLedgerEvents(), accountActivityPage, capacity)) {
          blocks.add(
              readOnlyText(
                  ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                  ReadOnlyDataContentV1.ToneV1.TEXT,
                  ledgerEventText(event)));
        }
      }
    } else if (accountActivityMode == AccountActivityMode.RISK) {
      RiskEventTimelineViewV1 timeline = riskTimeline(snapshot);
      itemCount = timeline.events().size();
      if (itemCount == 0) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.BODY,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                label("sxb.ui.account.activity.no_risk", "No committed risk events.")));
      } else {
        for (RiskEventTimelineViewV1.EventV1 event :
            TradingListWindowV1.page(timeline.events(), accountActivityPage, capacity)) {
          String detail =
              event.kind() == RiskEventTimelineViewV1.EventKindV1.MARKET
                      && !event.detail().isEmpty()
                  ? "  " + instrumentDisplayName(event.detail())
                  : "";
          blocks.add(
              readOnlyText(
                  ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                  readOnlyRiskEventTone(event.severity()),
                  riskEventKindText(event.kind())
                      + "  "
                      + riskEventSeverityText(event.severity())
                      + "  "
                      + label("sxb.ui.orders.fill_tick", "TICK")
                      + " "
                      + event.tick()
                      + detail));
        }
      }
    } else {
      List<CashTradingAccountReadViewV1.FillV1> fills =
          new ArrayList<CashTradingAccountReadViewV1.FillV1>(snapshot.account().recentFills());
      Collections.reverse(fills);
      itemCount = fills.size();
      if (itemCount == 0) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.BODY,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                label("sxb.ui.orders.no_fills", "No fills in this session.")));
      } else {
        blocks.add(
            readOnlyTable(
                "",
                fillColumns(),
                fillRows(TradingListWindowV1.page(fills, accountActivityPage, capacity)),
                "",
                null));
      }
    }
    int pages = Math.max(1, TradingListWindowV1.pageCount(itemCount, Math.max(1, capacity)));
    accountActivityPage = Math.max(0, Math.min(accountActivityPage, pages - 1));
    ReadOnlyDataContentV1.PagerV1 pager =
        new ReadOnlyDataContentV1.PagerV1(
            label("sxb.ui.account.activity.page", "PAGE")
                + " "
                + (accountActivityPage + 1)
                + "/"
                + pages,
            "<",
            ">",
            accountActivityPage > 0,
            accountActivityPage + 1 < pages,
            () -> buttonPressed(OPTION_ACCOUNT_ACTIVITY_PREVIOUS),
            () -> buttonPressed(OPTION_ACCOUNT_ACTIVITY_NEXT));
    return new ReadOnlyDataContentV1(
        labels,
        selectedIndex,
        index -> buttonPressed(OPTION_ACCOUNT_ACTIVITY_PREFIX + modes[index].id()),
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        pager);
  }

  private ReadOnlyDataContentV1 staleInspectorContent(CommittedSnapshotV1 current) {
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.WARNING,
            label("sxb.ui.runtime.stale_short", "LIVE DATA STALE / TRADING DISABLED")));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            label(
                "sxb.ui.runtime.stale",
                "Live data is temporarily unreadable. Trading is disabled; showing the last committed view.")));
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(current);
    if (selected.isPresent()) {
      FillStagedCommitMarketStateV1 market = selected.get();
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.TEXT,
              instrumentDisplayName(market.snapshot().instrumentId())));
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.CAPTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              label("sxb.ui.runtime.reference_price", "Reference price")
                  + " "
                  + priceText(market.snapshot().cleanMark())
                  + "  "
                  + label("sxb.ui.runtime.bid", "Bid")
                  + " "
                  + priceText(market.snapshot().bid())
                  + "  "
                  + label("sxb.ui.runtime.ask", "Ask")
                  + " "
                  + priceText(market.snapshot().ask())));
    } else {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              label("sxb.ui.order.no_market", "No committed market is available.")));
    }
    CashTradingAccountReadViewV1 account = current.account();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            label("sxb.ui.runtime.account", "Account")
                + "  "
                + label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + money(account.cashFree().minorUnits())
                + "  "
                + label("sxb.ui.runtime.reserved", "Reserved")
                + " "
                + money(account.orderReserved().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            label("sxb.ui.runtime.position_value", "Position value")
                + " "
                + money(current.positionValueMinorUnits())
                + "  "
                + label("sxb.ui.runtime.positions", "Positions")
                + " "
                + current.positionLots().size()
                + "  "
                + label("sxb.ui.runtime.active_orders", "Active orders")
                + " "
                + current.activeOrders().size()));
    if (!selected.isPresent()) {
      return new ReadOnlyDataContentV1(
          Collections.<String>emptyList(),
          0,
          null,
          Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
          blocks,
          null);
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    PositionAggregate position = aggregatePositions(current.positionLots()).get(instrumentId);
    if (position != null
        && !position.overflow
        && position.units > 0L
        && position.costMinor != Long.MIN_VALUE) {
      String average =
          HOLDING_PRICE_DISPLAY_PROJECTION.averageCostPriceText(position.costMinor, position.units);
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.INFO,
              label("sxb.ui.company.position_units", "Position")
                  + "  "
                  + position.units
                  + "  "
                  + label("sxb.ui.workstation.average_cost", "Average cost")
                  + " "
                  + average));
    }
    List<OrderReadViewV1> active = new ArrayList<OrderReadViewV1>();
    for (OrderReadViewV1 view : current.activeOrders()) {
      if (instrumentId.equals(view.order().instrumentId())) {
        active.add(view);
      }
    }
    if (!active.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.SECTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              label("sxb.ui.runtime.active_orders", "Active orders")));
      for (OrderReadViewV1 view : limited(active, 3)) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                ReadOnlyDataContentV1.ToneV1.TEXT,
                orderStatusText(view.order().status())
                    + "  "
                    + orderTypeText(view.order().orderType())
                    + " "
                    + sideText(view.order().side())
                    + " "
                    + view.order().remainingQuantity().units()));
      }
    }
    List<CashTradingAccountReadViewV1.FillV1> fills =
        new ArrayList<CashTradingAccountReadViewV1.FillV1>();
    for (CashTradingAccountReadViewV1.FillV1 fill : current.account().recentFills()) {
      if (instrumentId.equals(fill.instrumentId())) {
        fills.add(fill);
      }
    }
    if (!fills.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.SECTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              label("sxb.ui.orders.fills", "Fills")));
      for (CashTradingAccountReadViewV1.FillV1 fill :
          limited(TradingListWindowV1.latestFirst(fills, 3), 3)) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                ReadOnlyDataContentV1.ToneV1.TEXT,
                sideText(fill.side())
                    + " "
                    + fill.quantity().units()
                    + " @ "
                    + priceText(fill.fillPrice())));
      }
    }
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  private List<ReadOnlyDataContentV1.ColumnV1> accountPositionColumns() {
    return java.util.Arrays.asList(
        readOnlyColumn(
            label("sxb.ui.account.company", "COMPANY"), 0.22f, 120, UiTextAlignment.LEFT),
        readOnlyColumn(label("sxb.ui.orders.quantity", "QTY"), 0.10f, 54, UiTextAlignment.RIGHT),
        readOnlyColumn(label("sxb.ui.position.entry", "AVG"), 0.12f, 70, UiTextAlignment.RIGHT),
        readOnlyColumn(label("sxb.ui.workstation.last", "LAST"), 0.12f, 70, UiTextAlignment.RIGHT),
        readOnlyColumn(
            label("sxb.ui.runtime.position_value", "VALUE"), 0.18f, 100, UiTextAlignment.RIGHT),
        readOnlyColumn(label("sxb.ui.position.pnl", "PNL"), 0.26f, 130, UiTextAlignment.RIGHT));
  }

  private static AccountUnrealizedPnlReadViewV1 accountUnrealizedPnlSummary(
      CommittedSnapshotV1 snapshot) {
    return snapshot.account().unrealizedPnlSummary();
  }

  private static ReadOnlyDataContentV1.ToneV1 accountUnrealizedPnlTone(
      AccountUnrealizedPnlReadViewV1 summary) {
    switch (summary.direction()) {
      case POSITIVE:
        return ReadOnlyDataContentV1.ToneV1.POSITIVE;
      case NEGATIVE:
        return ReadOnlyDataContentV1.ToneV1.NEGATIVE;
      case FLAT:
        return ReadOnlyDataContentV1.ToneV1.MUTED;
      case UNAVAILABLE:
      default:
        return ReadOnlyDataContentV1.ToneV1.WARNING;
    }
  }

  private String accountUnrealizedPnlSummaryText(AccountUnrealizedPnlReadViewV1 summary) {
    String amount =
        summary.totalUnrealizedPnlMinorUnits().isPresent()
            ? signedMoney(summary.totalUnrealizedPnlMinorUnits().getAsLong())
            : "-";
    return label("sxb.ui.account.unrealized_pl", "Unrealized P&L")
        + "  "
        + amount
        + "  ("
        + summary.returnPercentText()
        + ")";
  }

  private List<ReadOnlyDataContentV1.RowV1> accountPositionRows(
      AccountUnrealizedPnlReadViewV1 summary) {
    List<ReadOnlyDataContentV1.RowV1> rows = new ArrayList<ReadOnlyDataContentV1.RowV1>();
    for (AccountUnrealizedPnlReadViewV1.PositionV1 position : summary.positions()) {
      String average =
          position.signedCostMinorUnits().isPresent() && position.signedUnits().isPresent()
              ? HOLDING_PRICE_DISPLAY_PROJECTION.averageCostPriceText(
                  position.signedCostMinorUnits().getAsLong(), position.signedUnits().getAsLong())
              : "-";
      boolean valued = position.isComplete();
      long pnl = position.unrealizedPnlMinorUnits().orElse(0L);
      ReadOnlyDataContentV1.ToneV1 tone =
          !valued
              ? ReadOnlyDataContentV1.ToneV1.MUTED
              : position.signedUnits().orElse(0L) < 0L
                  ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                  : pnl < 0L
                      ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                      : pnl > 0L
                          ? ReadOnlyDataContentV1.ToneV1.POSITIVE
                          : ReadOnlyDataContentV1.ToneV1.TEXT;
      rows.add(
          new ReadOnlyDataContentV1.RowV1(
              position.instrumentId(),
              java.util.Arrays.asList(
                  instrumentDisplayName(position.instrumentId()),
                  position.signedUnits().isPresent()
                      ? Long.toString(position.signedUnits().getAsLong())
                      : "-",
                  average,
                  position.lastMarkRaw().isPresent()
                      ? priceText(Price.ofRaw(position.lastMarkRaw().getAsLong()))
                      : "-",
                  valued && position.marketValueMinorUnits().isPresent()
                      ? money(position.marketValueMinorUnits().getAsLong())
                      : "-",
                  valued ? signedMoney(pnl) : "-"),
              tone));
    }
    return rows;
  }

  private void appendAccountRiskBlocks(
      List<ReadOnlyDataContentV1.BlockV1> blocks, CommittedSnapshotV1 snapshot) {
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            label("sxb.ui.risk.dashboard", "RISK & MARGIN").toUpperCase(Locale.ROOT)));
    Optional<RiskAccountProjectionReadViewV1> projectionOptional = riskAccountProjection(snapshot);
    if (!projectionOptional.isPresent()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.WARNING,
              label("sxb.ui.risk.unavailable", "Risk projection unavailable")));
      return;
    }
    RiskAccountProjectionReadViewV1 projection = projectionOptional.get();
    if (!projection.riskSnapshot().isPresent()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.WARNING,
              label("sxb.ui.risk.unavailable", "Risk snapshot unavailable")
                  + ": "
                  + riskUnavailableReasonText(projection.unavailableReason())));
      return;
    }
    StockRiskSnapshotV1 risk = projection.riskSnapshot().get();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            readOnlyRiskTone(risk.status()),
            riskStatusText(risk.status())
                + "   "
                + label("sxb.ui.runtime.margin_ratio", "MARGIN")
                + " "
                + marginRatioText(risk)
                + "   "
                + label("sxb.ui.risk.margin_equity", "EQUITY")
                + " "
                + money(risk.marginEquity().minorUnits())
                + "   "
                + label("sxb.ui.runtime.available_margin", "AVAILABLE")
                + " "
                + money(risk.availableMargin().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            label("sxb.ui.risk.gross_exposure", "GROSS")
                + " "
                + money(risk.grossExposure().minorUnits())
                + "   "
                + label("sxb.ui.risk.net_exposure", "NET")
                + " "
                + money(risk.netExposure().minorUnits())
                + "   "
                + label("sxb.ui.risk.initial_margin", "INITIAL")
                + " "
                + money(risk.initialMargin().minorUnits())
                + "   "
                + label("sxb.ui.risk.maintenance_margin", "MAINTENANCE")
                + " "
                + money(risk.maintenanceMargin().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            risk.loan().isPositive() || risk.debt().isPositive() || risk.payable().isPositive()
                ? ReadOnlyDataContentV1.ToneV1.WARNING
                : ReadOnlyDataContentV1.ToneV1.MUTED,
            label("sxb.ui.risk.loan", "LOAN")
                + " "
                + money(risk.loan().minorUnits())
                + "   "
                + label("sxb.ui.risk.debt", "DEBT")
                + " "
                + money(risk.debt().minorUnits())
                + "   "
                + label("sxb.ui.risk.payable", "PAYABLE")
                + " "
                + money(risk.payable().minorUnits())
                + "   "
                + label("sxb.ui.risk.risk_buffer", "RISK BUFFER")
                + " "
                + money(risk.riskBuffer().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            projection.buyInRequiredContractCount() > 0L
                ? ReadOnlyDataContentV1.ToneV1.WARNING
                : ReadOnlyDataContentV1.ToneV1.MUTED,
            label("sxb.ui.risk.recalled", "RECALLED")
                + " "
                + projection.recalledContractCount()
                + "   "
                + label("sxb.ui.risk.buy_in", "BUY-IN")
                + " "
                + projection.buyInRequiredContractCount()
                + "   "
                + label("sxb.ui.risk.active_orders", "RISK ORDERS")
                + " "
                + projection.activeRiskOrderCount()
                + "   "
                + label("sxb.ui.risk.breaker.title", "CIRCUIT BREAKERS")
                + " "
                + snapshot.circuitBreakerEvidence().size()));
  }

  private List<ReadOnlyDataContentV1.ColumnV1> fillColumns() {
    return java.util.Arrays.asList(
        readOnlyColumn(label("sxb.ui.ticket.side", "SIDE"), 0.10f, 52, UiTextAlignment.LEFT),
        readOnlyColumn(
            label("sxb.ui.account.company", "COMPANY"), 0.32f, 130, UiTextAlignment.LEFT),
        readOnlyColumn(label("sxb.ui.orders.quantity", "QTY"), 0.12f, 56, UiTextAlignment.RIGHT),
        readOnlyColumn(label("sxb.ui.orders.trigger", "PRICE"), 0.14f, 64, UiTextAlignment.RIGHT),
        readOnlyColumn(label("sxb.ui.orders.fee", "FEE"), 0.14f, 64, UiTextAlignment.RIGHT),
        readOnlyColumn(label("sxb.ui.position.pnl", "P&L"), 0.18f, 80, UiTextAlignment.RIGHT));
  }

  private List<ReadOnlyDataContentV1.RowV1> fillRows(
      List<CashTradingAccountReadViewV1.FillV1> fills) {
    List<ReadOnlyDataContentV1.RowV1> rows =
        new ArrayList<ReadOnlyDataContentV1.RowV1>(fills.size());
    for (CashTradingAccountReadViewV1.FillV1 fill : fills) {
      rows.add(
          new ReadOnlyDataContentV1.RowV1(
              fill.fillId(),
              java.util.Arrays.asList(
                  sideText(fill.side()),
                  instrumentDisplayName(fill.instrumentId()),
                  Long.toString(fill.quantity().units()),
                  priceText(fill.fillPrice()),
                  optionalMoney(fill.feeMinorUnits()),
                  optionalSignedMoney(fill.realizedPnlMinorUnits())),
              fill.side() == OrderSide.SELL
                  ? ReadOnlyDataContentV1.ToneV1.NEGATIVE
                  : ReadOnlyDataContentV1.ToneV1.POSITIVE));
    }
    return rows;
  }

  private static ReadOnlyDataContentV1.TextV1 readOnlyText(
      ReadOnlyDataContentV1.TextRoleV1 role, ReadOnlyDataContentV1.ToneV1 tone, String text) {
    return ReadOnlyDataContentV1.text(role, tone, text);
  }

  private static ReadOnlyDataContentV1.ActionV1 readOnlyAction(
      String id, String label, boolean enabled, boolean selected, Runnable activation) {
    return new ReadOnlyDataContentV1.ActionV1(id, label, enabled, selected, activation);
  }

  private static ReadOnlyDataContentV1.ColumnV1 readOnlyColumn(
      String header, float weight, int minimumWidth, UiTextAlignment alignment) {
    return new ReadOnlyDataContentV1.ColumnV1(header, weight, minimumWidth, alignment);
  }

  private static ReadOnlyDataContentV1.TableV1 readOnlyTable(
      String title,
      List<ReadOnlyDataContentV1.ColumnV1> columns,
      List<ReadOnlyDataContentV1.RowV1> rows,
      String selectedRowId,
      Table.SelectionListener selectionListener) {
    return ReadOnlyDataContentV1.table(
        title, columns, rows, selectedRowId == null ? "" : selectedRowId, selectionListener);
  }

  private static ReadOnlyDataContentV1.ToneV1 readOnlyRiskTone(CommittedSnapshotV1 snapshot) {
    if (!snapshot.riskResult().isPresent()) {
      return ReadOnlyDataContentV1.ToneV1.WARNING;
    }
    Optional<StockRiskSnapshotV1> risk = snapshot.riskResult().get().snapshot();
    return risk.isPresent()
        ? readOnlyRiskTone(risk.get().status())
        : ReadOnlyDataContentV1.ToneV1.WARNING;
  }

  private static ReadOnlyDataContentV1.ToneV1 readOnlyRiskTone(StockRiskStatusV1 status) {
    switch (status) {
      case HEALTHY:
        return ReadOnlyDataContentV1.ToneV1.SUCCESS;
      case NO_EXPOSURE:
        return ReadOnlyDataContentV1.ToneV1.MUTED;
      case WARNING:
      case MARGIN_CALL:
        return ReadOnlyDataContentV1.ToneV1.WARNING;
      case LIQUIDATION_REQUIRED:
        return ReadOnlyDataContentV1.ToneV1.CRITICAL;
      default:
        return ReadOnlyDataContentV1.ToneV1.MUTED;
    }
  }

  private static ReadOnlyDataContentV1.ToneV1 readOnlyRiskEventTone(
      RiskEventTimelineViewV1.SeverityV1 severity) {
    switch (severity) {
      case CRITICAL:
        return ReadOnlyDataContentV1.ToneV1.CRITICAL;
      case WARNING:
        return ReadOnlyDataContentV1.ToneV1.WARNING;
      case INFO:
      default:
        return ReadOnlyDataContentV1.ToneV1.MUTED;
    }
  }

  private void buildCompanyResearchView(float width, float height) {
    clearPriceChartView();
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    companyResearchWidth = viewWidth;
    CompanyResearchContentV1 content =
        companyResearchContent(displaySnapshot().orElse(null), viewHeight);
    companyResearchView =
        new CompanyResearchViewV1(
            viewWidth, viewHeight, content, this::selectCompanyResearchSection);
    if (companySectionSlideFrom != null) {
      int previous = companySectionSlideFrom.index();
      int current = companyResearchSection.index();
      if (previous >= 0 && current >= 0 && previous != current) {
        companyResearchView.tabs().setSelectionSlide(previous, companySectionSlideStartNanos);
      }
      companySectionSlideFrom = null;
      companySectionSlideStartNanos = Long.MIN_VALUE;
    }
    companyResearchUiRoot = new UiRoot(companyResearchView);
    for (UiNode target : companyResearchView.focusTargets()) {
      companyResearchUiRoot.registerFocusTarget(target);
    }
    companyResearchLayoutDirty = true;
  }

  private float companyResearchTabsVisibleWidth(float x, float width) {
    float right = x + width;
    if (workstationInspectorBounds != null
        && workstationInspectorBounds.x() > x
        && workstationInspectorBounds.x() < right) {
      right = Math.max(x + 1f, workstationInspectorBounds.x() - TradingWorkstationLayoutV1.GUTTER);
    }
    return Math.max(1f, right - x);
  }

  private void selectCompanyResearchSection(int index) {
    CompanyResearchSectionV1 next = CompanyResearchSectionV1.fromIndex(index);
    if (next != companyResearchSection) {
      companySectionSlideFrom = companyResearchSection;
      companySectionSlideStartNanos = System.nanoTime();
    }
    companyResearchSection = next;
    companyNewsPage = 0;
    workstationRebuildPending = nativeWorkstation;
  }

  private static String companyResearchSectionFallback(CompanyResearchSectionV1 section) {
    switch (section) {
      case OVERVIEW:
        return "Overview";
      case OPERATIONS_ASSETS:
        return "Operations & assets";
      case FINANCIALS:
        return "Financials";
      case OWNERSHIP:
        return "Ownership & equity";
      case NEWS:
        return "News";
      default:
        throw new IllegalArgumentException("unsupported company research section: " + section);
    }
  }

  private String financialMetricText(CompanyFinancialProjectionReadViewV1.MetricV1 metric) {
    if (metric.presentSourceCount() <= 0) {
      return label("sxb.ui.company.not_available", "N/A");
    }
    String known = money(metric.knownSumMinorUnits());
    return metric.complete()
        ? known
        : known + " (" + label("sxb.ui.company.partial", "Partial") + ")";
  }

  private String financialCoverageText(CompanyFinancialProjectionReadViewV1.MetricV1 metric) {
    return metric.presentSourceCount()
        + "/"
        + metric.sourceCount()
        + " "
        + label("sxb.ui.company.sources", "sources");
  }

  private String disruptionMetricText(OptionalLong value, boolean allKnown, String notAvailable) {
    if (!value.isPresent()) {
      return notAvailable;
    }
    String known = money(value.getAsLong());
    return allKnown ? known : known + " (" + label("sxb.ui.company.partial", "Partial") + ")";
  }

  private CompanyNewsFeedV1.FeedV1 companyNewsFeed(FillStagedCommitMarketStateV1 market) {
    String instrumentId = market.snapshot().instrumentId();
    List<PublicMarketSignalV1> signals =
        market.participantContext().isPresent()
            ? market.participantContext().get().sourceSignals()
            : Collections.<PublicMarketSignalV1>emptyList();
    List<GameMarketObservation> markets = companyMarketObservations(instrumentId);
    long gameDay = market.snapshot().dayId();
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return CompanyNewsFeedV1.project(markets, signals, gameDay);
    }
    return CompanyNewsFeedV1.projectWithHistory(
        markets, signals, gameDay, companyNewsArchiveForDisplay(), company.identity().companyId());
  }

  private CompanyNewsArchiveSnapshotV1 companyNewsArchiveForDisplay() {
    CommittedSnapshotV1 current = displaySnapshot().orElse(null);
    TradingRuntimeSessionV1 runtime = displayRuntimeSession().orElse(null);
    if (current == null) {
      companyNewsArchiveSnapshot = null;
      companyNewsArchiveRuntime = null;
      companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
      return companyNewsArchive;
    }
    if (current == companyNewsArchiveSnapshot && runtime == companyNewsArchiveRuntime) {
      return companyNewsArchive;
    }
    if (runtime == null) {
      return current == companyNewsArchiveSnapshot
          ? companyNewsArchive
          : new CompanyNewsArchiveSnapshotV1();
    }
    try {
      CompanyNewsArchiveSnapshotV1 archived =
          runtime.companyNewsArchive().orElse(new CompanyNewsArchiveSnapshotV1());
      companyNewsArchiveSnapshot = current;
      companyNewsArchiveRuntime = runtime;
      companyNewsArchive = archived;
      return archived;
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("company news archive unavailable", failure);
      companyNewsArchiveSnapshot = current;
      companyNewsArchiveRuntime = runtime;
      companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
      return companyNewsArchive;
    }
  }

  private List<GameMarketObservation> companyMarketObservations(String instrumentId) {
    if (!snapshot.isPresent() || instrumentId == null) {
      return Collections.emptyList();
    }
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company == null || company.coveredMarketIds().isEmpty()) {
      return Collections.emptyList();
    }
    Set<String> covered = new TreeSet<String>(company.coveredMarketIds());
    List<GameMarketObservation> result = new ArrayList<GameMarketObservation>();
    for (GameMarketObservation market : snapshot.get().markets()) {
      if (covered.contains(market.marketId())) {
        result.add(market);
      }
    }
    return result;
  }

  private String companyMarketFootprintText(CompanyLifecycleStateV1 state, int limit) {
    List<String> names = new ArrayList<String>();
    for (String marketId : state.coveredMarketIds()) {
      if (names.size() >= limit) {
        break;
      }
      names.add(economyMarketName(marketId));
    }
    if (names.isEmpty()) {
      return label(
          "sxb.ui.company.market_footprint_empty", "No public market footprint is available.");
    }
    String joined = String.join(", ", names);
    int remaining = state.coveredMarketIds().size() - names.size();
    return remaining > 0 ? joined + " +" + remaining : joined;
  }

  private String economyMarketName(String marketId) {
    if (snapshot.isPresent()) {
      for (org.sectorbourse.adapters.starsector.observation.GameMarketObservation market :
          snapshot.get().markets()) {
        if (market.marketId().equals(marketId)) {
          return market.name();
        }
      }
    }
    return label("sxb.ui.company.market_name_unavailable", "Market details unavailable");
  }

  private String companyBlockerSummary(CompanyLifecycleStateV1 state) {
    if (state.blockers().isEmpty()) {
      return label("sxb.ui.company.blockers_none", "None");
    }
    List<String> names = new ArrayList<String>();
    for (CompanyLifecycleBlockerV1 blocker : state.blockers()) {
      if (names.size() >= 2) {
        break;
      }
      names.add(companyBlockerText(blocker));
    }
    String joined = String.join(", ", names);
    int remaining = state.blockers().size() - names.size();
    return remaining > 0 ? joined + " +" + remaining : joined;
  }

  private String companyBlockerText(CompanyLifecycleBlockerV1 blocker) {
    switch (blocker) {
      case PLAYER_OWNED_MARKET:
        return label("sxb.ui.company.blocker.player_owned", "Player-controlled market");
      case NON_PUBLIC_MARKET:
        return label("sxb.ui.company.blocker.non_public", "Non-public market");
      case UNCLASSIFIED_INDUSTRY:
        return label("sxb.ui.company.blocker.unclassified", "Industry not classified");
      case INSUFFICIENT_COMPLETE_WINDOW:
        return label("sxb.ui.company.blocker.window", "Observation period incomplete");
      case INSUFFICIENT_ECONOMIC_FLOW:
        return label("sxb.ui.company.blocker.flow", "Operating value too low");
      case INSUFFICIENT_ASSET_PROXY:
        return label("sxb.ui.company.blocker.assets", "Asset value too low");
      case INSUFFICIENT_SECTOR_COVERAGE:
        return label("sxb.ui.company.blocker.coverage", "Industry coverage incomplete");
      case QUALITY_NOT_VALID:
        return label("sxb.ui.company.blocker.quality", "Market data quality insufficient");
      case HISTORY_NOT_MATURE:
        return label("sxb.ui.company.blocker.history", "Company history incomplete");
      case OWNERSHIP_REVIEW:
        return label("sxb.ui.company.blocker.ownership", "Ownership review pending");
      case MARKET_MISSING:
        return label("sxb.ui.company.blocker.market_missing", "Market data missing");
      case INSTRUMENT_SUSPENDED:
        return label("sxb.ui.company.blocker.suspended", "Trading suspended");
      case DELIST_PENDING:
        return label("sxb.ui.company.blocker.delisting", "Delisting pending");
      case SETTLED:
        return label("sxb.ui.company.blocker.settled", "Settled");
      default:
        throw new AssertionError("unreachable company blocker");
    }
  }

  private String companySignalKindText(PublicMarketSignalKindV1 kind) {
    switch (kind) {
      case MARKET_STRESS:
        return label("sxb.ui.attribution.kind.market_stress", "Market stress");
      case MARKET_RECOVERY:
        return label("sxb.ui.attribution.kind.market_recovery", "Market recovery");
      case INDUSTRY_DISRUPTION:
        return label("sxb.ui.attribution.kind.industry_disruption", "Industry disruption");
      case INDUSTRY_ONLINE:
        return label("sxb.ui.attribution.kind.industry_online", "Industry online");
      case INDUSTRY_UPGRADED:
        return label("sxb.ui.attribution.kind.industry_upgraded", "Industry upgraded");
      case INDUSTRY_OFFLINE:
        return label("sxb.ui.attribution.kind.industry_offline", "Industry offline");
      case COMMODITY_DEFICIT:
        return label("sxb.ui.attribution.kind.commodity_deficit", "Commodity deficit");
      case COMMODITY_EXCESS:
        return label("sxb.ui.attribution.kind.commodity_excess", "Commodity excess");
      case CAMPAIGN_EVENT:
        return label("sxb.ui.attribution.kind.campaign_event", "Campaign event");
      case FACTION_HOSTILITY:
        return label("sxb.ui.attribution.kind.faction_hostility", "Faction hostility");
      case COLONY_ESTABLISHED:
        return label("sxb.ui.attribution.kind.colony_established", "Colony established");
      case COLONY_LOST:
        return label("sxb.ui.attribution.kind.colony_lost", "Colony lost");
      case MARKET_UPGRADED:
        return label("sxb.ui.attribution.kind.market_upgraded", "Market upgraded");
      case MARKET_DOWNGRADED:
        return label("sxb.ui.attribution.kind.market_downgraded", "Market downgraded");
      case STATION_ADDED:
        return label("sxb.ui.attribution.kind.station_added", "Station added");
      case STATION_REMOVED:
        return label("sxb.ui.attribution.kind.station_removed", "Station removed");
      case GATEWAY_OPENED:
        return label("sxb.ui.attribution.kind.gateway_opened", "Gateway opened");
      case TERRAFORMING_COMPLETED:
        return label("sxb.ui.attribution.kind.terraforming_completed", "Terraforming completed");
      default:
        throw new AssertionError("unreachable public signal kind");
    }
  }

  private String companySignalPressureText(PublicMarketSignalV1 signal) {
    long effectiveMinorUnits = signal.effectivePressureDeltaBps().minorUnits();
    return archivedSignalPressureText(effectiveMinorUnits);
  }

  private String archivedSignalPressureText(long effectiveMinorUnits) {
    BigDecimal percent = BigDecimal.valueOf(effectiveMinorUnits, 6).stripTrailingZeros();
    String sign = percent.signum() > 0 ? "+" : "";
    return sign + percent.toPlainString() + "%";
  }

  private String companyLifecycleNewsText(CompanyLifecycleReasonCodeV1 reason) {
    switch (reason) {
      case COMPANY_REGISTERED:
        return label("sxb.ui.company.news_lifecycle_registered", "Company registered");
      case COMPANY_LISTED:
        return label("sxb.ui.company.lifecycle.active_short", "Listed");
      case INSTRUMENT_SUSPENDED:
        return label("sxb.ui.company.lifecycle.suspended", "Suspended");
      case DELIST_REVIEW_STARTED:
        return label("sxb.ui.company.lifecycle.delisting", "Delisting");
      case INSTRUMENT_SETTLED:
        return label("sxb.ui.company.lifecycle.settled", "Settled");
      case MARKET_TOMBSTONE_CONFIRMED:
        return label("sxb.ui.company.news_lifecycle_market_removed", "Market removed");
      case MARKET_REPLACED:
        return label("sxb.ui.company.news_lifecycle_market_replaced", "Market replaced");
      case ENVIRONMENT_RESET:
        return label("sxb.ui.company.news_lifecycle_economy_reset", "Economy reset");
      default:
        return label("sxb.ui.company.news_lifecycle_update", "Corporate update");
    }
  }

  private void renderOrdersSidePanel(float width, float height, CommittedSnapshotV1 snapshot) {
    buildTradingPanelView(width, height, ordersSidePanelContent(snapshot), 8, 5);
  }

  private TradingFormContentV1 ordersSidePanelContent(CommittedSnapshotV1 snapshot) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            label("sxb.ui.orders.control", "ORDER CONTROL").toUpperCase(Locale.ROOT)));
    if (terminalOrderHistory) {
      int completed = 0;
      int cancelled = 0;
      for (OrderReadViewV1 view : snapshot.terminalOrders()) {
        if (view.order().status() == OrderStatus.COMPLETED) {
          completed++;
        } else if (view.order().status() == OrderStatus.CANCELLED
            || view.order().status() == OrderStatus.PARTIALLY_FILLED_CANCELLED) {
          cancelled++;
        }
      }
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.INFO,
              label("sxb.ui.orders.history_title", "ORDER HISTORY")
                  + " "
                  + snapshot.terminalOrders().size()
                  + "   "
                  + orderStatusText(OrderStatus.COMPLETED)
                  + " "
                  + completed
                  + "   "
                  + orderStatusText(OrderStatus.CANCELLED)
                  + " "
                  + cancelled));
    } else {
      int buys = 0;
      int sells = 0;
      for (OrderReadViewV1 view : snapshot.activeOrders()) {
        if (view.order().side() == OrderSide.BUY) {
          buys++;
        } else {
          sells++;
        }
      }
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.INFO,
              label("sxb.ui.orders.section", "Working orders")
                  + " "
                  + snapshot.activeOrders().size()
                  + "   "
                  + label("sxb.ui.ticket.buy", "BUY")
                  + " "
                  + buys
                  + "   "
                  + label("sxb.ui.ticket.sell", "SELL")
                  + " "
                  + sells));
    }
    String marginRatio =
        snapshot.riskResult().flatMap(result -> result.snapshot()).isPresent()
            ? marginRatioText(snapshot.riskResult().get().snapshot().get())
            : "-";
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            label("sxb.ui.runtime.reserved", "RESERVED")
                + " "
                + money(snapshot.account().orderReserved().minorUnits())
                + "   "
                + label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + money(snapshot.account().cashFree().minorUnits())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            riskTone(snapshot),
            label("sxb.ui.runtime.risk", "RISK")
                + " "
                + riskStateText(snapshot)
                + "   "
                + label("sxb.ui.runtime.margin_ratio", "Margin ratio")
                + " "
                + marginRatio));
    Optional<OrderReadViewV1> selected = selectedOrder(snapshot);
    if (!selected.isPresent()) {
      blocks.add(TradingFormContentV1.divider());
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              terminalOrderHistory
                  ? label(
                      "sxb.ui.orders.select_history_prompt",
                      "Select a historical order to inspect its details.")
                  : label(
                      "sxb.ui.orders.select_prompt",
                      "Select a working order to inspect its details.")));
      return new TradingFormContentV1(blocks);
    }
    OrderV2 order = selected.get().order();
    blocks.add(TradingFormContentV1.divider());
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            label("sxb.ui.orders.selected", "SELECTED ORDER").toUpperCase(Locale.ROOT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            instrumentDisplayName(order.instrumentId())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            order.side() == OrderSide.SELL
                ? TradingFormContentV1.ToneV1.NEGATIVE
                : TradingFormContentV1.ToneV1.POSITIVE,
            sideText(order.side())
                + "  "
                + orderTypeText(order.orderType())
                + "  "
                + orderStatusText(order.status())));
    order
        .reasonCode()
        .ifPresent(
            reason ->
                blocks.add(
                    TradingFormContentV1.text(
                        TradingFormContentV1.TextRoleV1.CAPTION,
                        TradingFormContentV1.ToneV1.MUTED,
                        label("sxb.ui.orders.reason", "REASON") + " " + orderReasonText(reason))));
    long filled;
    try {
      filled =
          Math.subtractExact(order.requestedQuantity().units(), order.remainingQuantity().units());
    } catch (ArithmeticException overflow) {
      filled = -1L;
    }
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            label("sxb.ui.orders.quantity", "QUANTITY")
                + " "
                + order.remainingQuantity().units()
                + "/"
                + order.requestedQuantity().units()
                + "   "
                + label("sxb.ui.orders.filled", "FILLED")
                + " "
                + (filled < 0L ? "-" : Long.toString(filled))));
    String price =
        order.limitPrice().isPresent()
            ? priceText(order.limitPrice().get())
            : order.triggerPrice().isPresent()
                ? priceText(order.triggerPrice().get())
                : label("sxb.ui.orders.market", "MKT");
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.INFO,
            label("sxb.ui.orders.trigger", "PRICE")
                + " "
                + price
                + "   "
                + label("sxb.ui.orders.time_in_force", "TIF")
                + " "
                + orderTimeInForceText(order.timeInForce())));
    if (selected.get().reservation().isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              label("sxb.ui.runtime.reserved", "RESERVED")
                  + " "
                  + money(selected.get().reservation().get().totalCashReservation().minorUnits())));
    } else if (terminalOrderHistory) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              label(
                  "sxb.ui.orders.history_read_only",
                  "Terminal orders cannot be cancelled and reserve no cash")));
    }
    if (!order.status().isTerminal()) {
      String actionId = OPTION_CANCEL_PREFIX + order.orderId();
      blocks.add(TradingFormContentV1.spacer(2));
      blocks.add(
          TradingFormContentV1.row(
              28,
              4,
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "cancel-selected-order",
                      label("sxb.ui.orders.cancel_action", "CANCEL ORDER"),
                      !isRuntimeViewStale(),
                      false,
                      TradingFormContentV1.ToneV1.NEGATIVE,
                      () -> buttonPressed(actionId)),
                  1f,
                  120)));
    }
    return new TradingFormContentV1(blocks);
  }

  private TradingFormContentV1.ToneV1 riskTone(CommittedSnapshotV1 snapshot) {
    if (!snapshot.riskResult().isPresent()) {
      return TradingFormContentV1.ToneV1.WARNING;
    }
    Optional<StockRiskSnapshotV1> risk = snapshot.riskResult().get().snapshot();
    if (!risk.isPresent()) {
      return TradingFormContentV1.ToneV1.WARNING;
    }
    switch (risk.get().status()) {
      case HEALTHY:
        return TradingFormContentV1.ToneV1.SUCCESS;
      case NO_EXPOSURE:
        return TradingFormContentV1.ToneV1.MUTED;
      case WARNING:
      case MARGIN_CALL:
        return TradingFormContentV1.ToneV1.WARNING;
      case LIQUIDATION_REQUIRED:
        return TradingFormContentV1.ToneV1.CRITICAL;
      default:
        return TradingFormContentV1.ToneV1.MUTED;
    }
  }

  /** 公司侧栏始终说明公司行动能力状态，不能因分红 runtime 缺失留下整块空面板。 */
  private void renderCompanySidePanel(
      float x, float y, float width, float height, CommittedSnapshotV1 snapshot) {
    buildTradingPanelView(width, height, companySidePanelContent(snapshot), 8, 5);
  }

  private TradingFormContentV1 companySidePanelContent(CommittedSnapshotV1 snapshot) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            productLabel("sxb.ui.company.actions", "CORPORATE ACTIONS", "公司行动")
                .toUpperCase(Locale.ROOT)));
    Optional<CompanyCatalogEntryV1> catalogCompany = selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.INFO,
              productLabel("sxb.ui.company.lifecycle_status", "LIFECYCLE", "生命周期")
                  + " "
                  + catalogCompanyStatusText(catalogCompany.get())));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              productLabel(
                  "sxb.ui.company.catalog_trade_unavailable",
                  "Trading is unavailable because this catalog candidate has no listed instrument "
                      + "in the current save.",
                  "该公司是目录候选，当前存档没有对应上市标的，因此不能交易。")));
      return new TradingFormContentV1(blocks);
    }
    appendSelectedCompanySideSummary(blocks, snapshot);
    if (!dividendUiProvider.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              productLabel(
                  "sxb.ui.dividend.empty.no_runtime",
                  "No dividend runtime is active in this stock-only session.",
                  "当前股票模式没有运行中的分红系统。")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.INFO,
              label("sxb.ui.company.lifecycle_status", "LIFECYCLE")
                  + " "
                  + companyLifecycleForSelected(snapshot)));
      return new TradingFormContentV1(blocks);
    }
    appendDividendSideBlocks(blocks);
    return new TradingFormContentV1(blocks);
  }

  private void appendSelectedCompanySideSummary(
      List<TradingFormContentV1.BlockV1> blocks, CommittedSnapshotV1 snapshot) {
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return;
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return;
    }
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.INFO,
            label("sxb.ui.company.faction", "FACTION")
                + " "
                + factionDisplayName(company.identity().factionId())
                + "   "
                + label("sxb.ui.company.industry", "INDUSTRY")
                + " "
                + sectorDisplayName(company.identity().normalizedSector())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            company.listed() ? TradingFormContentV1.ToneV1.TEXT : TradingFormContentV1.ToneV1.MUTED,
            label("sxb.ui.company.lifecycle_status", "STATUS")
                + " "
                + companyLifecycleText(company.instrumentLifecycle())
                + "   "
                + label("sxb.ui.company.listed", "LISTING")
                + " "
                + (company.listed()
                    ? label("sxb.ui.company.listed_active", "ACTIVE")
                    : label("sxb.ui.company.listed_inactive", "NOT LISTED"))
                + "   "
                + label("sxb.ui.company.covered_markets", "MARKETS")
                + " "
                + company.coveredMarketIds().size()));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.TEXT,
            label("sxb.ui.company.market_cap", "MARKET CAP")
                + " "
                + companyMarketCapText(instrumentId, selected.get())
                + "   "
                + label("sxb.ui.company.asset_proxy", "COMPANY ASSETS (EST.)")
                + " "
                + companyFinancialForDisplay(instrumentId, selected.get())
                    .filter(value -> value.assetBaseMinorUnits().isPresent())
                    .map(value -> money(value.assetBaseMinorUnits().getAsLong()))
                    .orElse(label("sxb.ui.company.not_available", "N/A"))));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.INFO,
            companyFundamentalCompactLine(instrumentId, selected.get())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            company.blockers().isEmpty()
                ? TradingFormContentV1.ToneV1.MUTED
                : TradingFormContentV1.ToneV1.WARNING,
            label("sxb.ui.company.blockers", "BLOCKERS") + " " + companyBlockerSummary(company)));
  }

  private String companyLifecycleForSelected(CommittedSnapshotV1 snapshot) {
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return label("sxb.ui.company.not_available", "N/A");
    }
    CompanyLifecycleStateV1 company =
        companyForInstrumentPresentation(selected.get().snapshot().instrumentId());
    return company == null
        ? label("sxb.ui.company.not_available", "N/A")
        : companyLifecycleText(company.instrumentLifecycle());
  }

  private void renderDiagnosticsSidePanel(
      float x, float y, float width, float height, CommittedSnapshotV1 snapshot) {
    buildTradingPanelView(width, height, diagnosticsSidePanelContent(), 8, 5);
  }

  private TradingFormContentV1 diagnosticsSidePanelContent() {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            label("sxb.ui.diagnostic.actions", "DIAGNOSTIC ACTIONS").toUpperCase(Locale.ROOT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.MUTED,
            label("sxb.ui.diagnostic.actions_help", "状态详情已集中到主区；这里提供迁移复核、导出和验收动作。")));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    OPTION_EXPORT_DIAGNOSTICS,
                    label("sxb.ui.command.export_diagnostics", "Export diagnostics"),
                    true,
                    false,
                    TradingFormContentV1.ToneV1.INFO,
                    () -> buttonPressed(OPTION_EXPORT_DIAGNOSTICS)),
                1f,
                120)));
    CompanyCatalogMigrationUiPort.PreviewV1 migrationPreview =
        effectiveCompanyCatalogMigrationPreview();
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    OPTION_COMPANY_MIGRATION_REVIEW,
                    companyCatalogMigrationActionLabel(),
                    true,
                    false,
                    migrationPreview.state() == CompanyCatalogMigrationUiPort.StateV1.READY
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : migrationPreview.state() == CompanyCatalogMigrationUiPort.StateV1.BLOCKED
                            ? TradingFormContentV1.ToneV1.WARNING
                            : TradingFormContentV1.ToneV1.INFO,
                    () -> buttonPressed(OPTION_COMPANY_MIGRATION_REVIEW)),
                1f,
                120)));
    if (testTools.enabled()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              label("sxb.ui.test.actions", "ACCEPTANCE")));
      for (TerminalTestToolHost.Action action : testTools.actions()) {
        String optionId = OPTION_TEST_PREFIX + action.id();
        blocks.add(
            TradingFormContentV1.row(
                30,
                4,
                TradingFormContentV1.buttonCell(
                    new TradingFormContentV1.ActionV1(
                        optionId,
                        formatTestActionLabel(action),
                        true,
                        false,
                        TradingFormContentV1.ToneV1.INFO,
                        () -> buttonPressed(optionId)),
                    1f,
                    120)));
      }
    }
    return new TradingFormContentV1(blocks);
  }

  private int accountActivityCapacity(float height) {
    int maximumRows =
        accountActivityMode == AccountActivityMode.FILLS
            ? displaySettings.visibleFillLimit()
            : accountActivityMode == AccountActivityMode.RISK ? 8 : 40;
    return Math.max(1, tableRowCapacity(height - 50f, 52f, 18f, maximumRows));
  }

  private String accountActivityModeText(AccountActivityMode mode) {
    switch (mode) {
      case LEDGER:
        return label("sxb.ui.account.activity.ledger", "LEDGER");
      case FILLS:
        return label("sxb.ui.account.activity.fills", "FILLS");
      case RISK:
        return label("sxb.ui.account.activity.risk", "RISK EVENTS");
      default:
        throw new IllegalStateException("unknown account activity mode");
    }
  }

  private String ledgerEventText(AccountLedgerEventV1 event) {
    StringBuilder text = new StringBuilder(ledgerEventKindText(event.kind()));
    text.append("  ")
        .append(label("sxb.ui.column.game_day", "DAY"))
        .append(' ')
        .append(StarsectorCampaignTime.gameDate(event.gameDay()))
        .append("  ")
        .append(label("sxb.ui.orders.fill_tick", "TICK"))
        .append(' ')
        .append(event.transactionTick());
    boolean hasDelta = false;
    hasDelta |=
        appendLedgerDelta(text, "sxb.ui.account.ledger.cash", "CASH", event.cashFreeMinorDelta());
    if (event.cashMinorDelta() != event.cashFreeMinorDelta()) {
      hasDelta |=
          appendLedgerDelta(
              text, "sxb.ui.account.ledger.cash_total", "CASH TOTAL", event.cashMinorDelta());
    }
    hasDelta |=
        appendLedgerDelta(
            text, "sxb.ui.account.ledger.margin", "MARGIN", event.marginLoanMinorDelta());
    hasDelta |=
        appendLedgerDelta(text, "sxb.ui.account.ledger.debt", "DEBT", event.debtMinorDelta());
    hasDelta |=
        appendLedgerDelta(text, "sxb.ui.account.ledger.pnl", "P&L", event.realizedPnlMinorDelta());
    hasDelta |=
        appendLedgerDelta(
            text, "sxb.ui.account.ledger.dividend", "DIVIDEND", event.dividendIncomeMinorDelta());
    hasDelta |=
        appendLedgerDelta(
            text, "sxb.ui.account.ledger.expense", "EXPENSE", event.expenseMinorDelta());
    if (!hasDelta) {
      text.append("  ")
          .append(label("sxb.ui.account.ledger.no_cash_effect", "NO AGGREGATE CASH EFFECT"));
    }
    if (event.instrumentId() != null) {
      text.append("  ").append(instrumentDisplayName(event.instrumentId()));
      if (event.quantityUnits() != null) {
        text.append(" x").append(event.quantityUnits().longValue());
      }
    }
    return text.toString();
  }

  private boolean appendLedgerDelta(
      StringBuilder text, String key, String fallback, long minorDelta) {
    if (minorDelta == 0L) {
      return false;
    }
    text.append("  ").append(label(key, fallback)).append(' ').append(signedMoney(minorDelta));
    return true;
  }

  private String ledgerEventKindText(LedgerTransactionKind kind) {
    switch (kind) {
      case OPENING_BALANCE:
        return label("sxb.ui.ledger.kind.opening_balance", "OPENING BALANCE");
      case DEPOSIT:
        return label("sxb.ui.ledger.kind.deposit", "DEPOSIT");
      case WITHDRAWAL:
        return label("sxb.ui.ledger.kind.withdrawal", "WITHDRAWAL");
      case CASH_RECLASSIFICATION:
        return label("sxb.ui.ledger.kind.cash_reclassification", "CASH TRANSFER");
      case ORDER_RESERVATION:
        return label("sxb.ui.ledger.kind.order_reservation", "ORDER RESERVE");
      case TRADE_SETTLEMENT:
        return label("sxb.ui.ledger.kind.trade_settlement", "TRADE SETTLEMENT");
      case FEE:
        return label("sxb.ui.ledger.kind.fee", "FEE");
      case INTEREST_ACCRUAL:
        return label("sxb.ui.ledger.kind.interest_accrual", "INTEREST");
      case BORROW_FEE_ACCRUAL:
        return label("sxb.ui.ledger.kind.borrow_fee_accrual", "BORROW FEE");
      case FINANCING_FEE_ACCRUAL:
        return label("sxb.ui.ledger.kind.financing_fee_accrual", "FINANCING FEE");
      case DIVIDEND_ACCRUAL:
        return label("sxb.ui.ledger.kind.dividend_accrual", "DIVIDEND ACCRUAL");
      case DIVIDEND_PAYMENT:
        return label("sxb.ui.ledger.kind.dividend_payment", "DIVIDEND PAYMENT");
      case DEBT_REPAYMENT:
        return label("sxb.ui.ledger.kind.debt_repayment", "DEBT REPAYMENT");
      case LOAN_REPAYMENT:
        return label("sxb.ui.ledger.kind.loan_repayment", "LOAN REPAYMENT");
      case OBLIGATION_PAYMENT:
        return label("sxb.ui.ledger.kind.obligation_payment", "OBLIGATION PAYMENT");
      case LIQUIDATION:
        return label("sxb.ui.ledger.kind.liquidation", "LIQUIDATION");
      case TERMINATION_SETTLEMENT:
        return label("sxb.ui.ledger.kind.termination_settlement", "TERMINATION");
      case ROUNDING_ADJUSTMENT:
        return label("sxb.ui.ledger.kind.rounding_adjustment", "ROUNDING");
      case REVERSAL:
        return label("sxb.ui.ledger.kind.reversal", "REVERSAL");
      case LEGACY_MIGRATION:
        return label("sxb.ui.ledger.kind.legacy_migration", "LEGACY MIGRATION");
      case GAP_SETTLEMENT:
        return label("sxb.ui.ledger.kind.gap_settlement", "GAP SETTLEMENT");
      default:
        return label("sxb.ui.ledger.kind.other", "ACCOUNT MOVEMENT");
    }
  }

  private static int tableRowCapacity(
      float height, float fixedHeight, float rowHeight, int maximumRows) {
    return Math.max(
        1,
        TradingListWindowV1.rowCapacity(height, fixedHeight, rowHeight, Math.max(1, maximumRows)));
  }

  private String riskStateText(CommittedSnapshotV1 snapshot) {
    if (!snapshot.riskResult().isPresent()) {
      return riskUnavailableReasonText(Optional.<StockRiskReasonCodeV1>empty());
    }
    if (snapshot.riskResult().get().snapshot().isPresent()) {
      return riskStatusText(snapshot.riskResult().get().snapshot().get().status());
    }
    return riskUnavailableReasonText(snapshot.riskResult().get().reasonCode());
  }

  private void renderWorkstationCommoditySummary(TooltipMakerAPI ui, float width) {
    ui.setParaSmallOrbitron();
    addFittedPara(
        ui,
        productLabel("sxb.ui.commodity.screener", "COMMODITY SCREENER", "商品行情"),
        WORKSTATION_MUTED,
        0f);
    ui.setParaFontDefault();
    if (!productQuoteView.isPresent()) {
      addFittedPara(
          ui,
          productQuoteReadError == null
              ? productLabel(
                  "sxb.ui.commodity.collecting",
                  "Collecting real commodity quotes. No synthetic rows are shown.",
                  "正在收集真实商品报价，不显示合成数据。")
              : productQuoteReadError,
          WORKSTATION_MUTED,
          6f);
      return;
    }
    addFittedPara(
        ui,
        productQuoteView.get().quotes().size()
            + " "
            + productLabel("sxb.ui.commodity.listed", "commodity quotes", "商品报价"),
        WORKSTATION_INFO,
        3f);
    addFittedPara(
        ui,
        String.format(
            Locale.ROOT,
            "%-14s %9s %8s %8s %8s %5s",
            productLabel("sxb.ui.commodity.column.name", "NAME", "名称"),
            productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK"),
            productLabel("sxb.ui.commodity.column.bid", "BID", "买价"),
            productLabel("sxb.ui.commodity.column.ask", "ASK", "卖价"),
            productLabel("sxb.ui.commodity.mid", "MID", "中间价"),
            productLabel("sxb.ui.commodity.column.markets", "MKTS", "市场")),
        WORKSTATION_MUTED,
        5f);
    int count = 0;
    for (ProductQuoteUiProvider.ProductQuoteV1 quote :
        limited(productQuoteView.get().quotes(), displaySettings.visibleMarketLimit())) {
      ButtonAPI button =
          ui.addButton(
              commodityMarketRowText(quote),
              OPTION_SELECT_COMMODITY_PREFIX + quote.key().optionToken(),
              selectedCommodityKey != null && selectedCommodityKey.equals(quote.key())
                  ? WORKSTATION_ACCENT
                  : WORKSTATION_TEXT,
              selectedCommodityKey != null && selectedCommodityKey.equals(quote.key())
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
          productLabel(
              "sxb.ui.commodity.empty",
              "No committed commodity quotes are available.",
              "当前没有已提交商品报价。"),
          WORKSTATION_MUTED,
          6f);
    }
  }

  private void renderWorkstationCommodityQuote(TooltipMakerAPI ui, float width) {
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = selectedCommodityQuote();
    if (!selected.isPresent()) {
      addFittedPara(
          ui,
          productLabel(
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
        commodityDisplayName(quote.key()) + "   " + priceText(Price.ofRaw(quote.midRaw())),
        WORKSTATION_ACCENT,
        1f);
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        productLabel(
            "sxb.ui.commodity.cash_settlement_note",
            "This is a cash-settled contract. No physical commodity is delivered.",
            "这是现金结算合约，不交付实物商品。"),
        WORKSTATION_INFO,
        4f);
    addFittedPara(
        ui,
        productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
            + "  "
            + commodityTickText(quote.gameDay(), quote.tick())
            + "     "
            + productLabel("sxb.ui.runtime.bid", "BID", "买价")
            + "  "
            + optionalPriceText(quote.bidRaw())
            + "     "
            + productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
            + "  "
            + optionalPriceText(quote.askRaw())
            + "     "
            + productLabel("sxb.ui.commodity.mid", "MID", "中间价")
            + "  "
            + priceText(Price.ofRaw(quote.midRaw())),
        WORKSTATION_TEXT,
        3f);
    addFittedPara(
        ui,
        productLabel("sxb.ui.commodity.markets", "MARKETS", "参与市场")
            + "  "
            + quote.marketCount()
            + "     "
            + productLabel("sxb.ui.commodity.real_daily_bars", "REAL DAILY BARS", "真实日线")
            + "  "
            + (productQuoteView.isPresent() ? productQuoteView.get().history().size() : 0),
        WORKSTATION_TEXT,
        3f);
    addFittedPara(
        ui,
        productLabel(
            "sxb.ui.commodity.no_volume",
            "No volume is shown because commodity volume is not available from this quote stream.",
            "该报价流没有可靠成交量，因此不显示成交量。"),
        WORKSTATION_MUTED,
        3f);
    // 预留宽度参数供未来状态徽标使用，保持与股票详情相同的文本截断策略。
    if (width < 300f) {
      addFittedPara(
          ui,
          productLabel(
              "sxb.ui.commodity.compact_hint",
              "Use the market list to switch commodities.",
              "可通过商品列表切换商品。"),
          WORKSTATION_MUTED,
          2f);
    }
  }

  private void buildWorkstationPriceChart(float x, float y, float width, float height) {
    clearMarketScreenerView();
    clearReadOnlyDataView();
    companyResearchUiRoot = null;
    companyResearchView = null;
    companyResearchLayoutDirty = false;
    companyResearchWidth = 0f;
    chartAxisLabels = Collections.emptyList();
    chartPriceAxisLabels = Collections.emptyList();
    if (!isCommodityWorkspaceActive()) {
      buildStockPriceChart(x, y, width, height);
      return;
    }
    boolean compactIndicatorControls = width < 1080f;
    boolean commodityChart = isCommodityWorkspaceActive();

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
        String periodText = chartQuickPeriodText(period);
        float periodWidth = buttonWidthForText(periodText, 38f);
        addWorkstationButtonAt(
            periodX,
            y + 4f,
            periodWidth,
            22f,
            periodText,
            OPTION_CHART_PERIOD_PREFIX + period.name(),
            chartPeriod == period ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
            chartPeriod == period ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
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
            chartMode == ChartMode.CANDLE
                ? label("sxb.ui.chart.candle", "CANDLE")
                : label("sxb.ui.chart.line", "LINE"),
            OPTION_CHART_MODE_CYCLE,
            WORKSTATION_INFO,
            true);
    controlsRight =
        addRightAlignedChartControl(
            controlsRight,
            y,
            46f,
            label("sxb.ui.chart.follow", "LATEST"),
            OPTION_CHART_FOLLOW,
            chartViewport.isAtLatest() ? WORKSTATION_MUTED : WORKSTATION_ACCENT,
            chartViewport.canPanNewer());
    controlsRight =
        addRightAlignedChartControl(
            controlsRight,
            y,
            38f,
            label("sxb.ui.chart.reset", "RESET"),
            OPTION_CHART_RESET,
            WORKSTATION_MUTED,
            true);
    if (!commodityChart && compactIndicatorControls) {
      controlsRight =
          addRightAlignedChartControl(
              controlsRight,
              y,
              58f,
              chartIndicatorText(),
              OPTION_CHART_INDICATOR_CYCLE,
              chartIndicator == PriceChartIndicatorV1.NONE ? WORKSTATION_INFO : WORKSTATION_ACCENT,
              true);
    } else if (!commodityChart) {
      controlsRight =
          addRightAlignedChartControl(
              controlsRight,
              y,
              42f,
              "KDJ",
              OPTION_CHART_KDJ,
              chartIndicator == PriceChartIndicatorV1.KDJ ? WORKSTATION_ACCENT : WORKSTATION_INFO,
              true);
      controlsRight =
          addRightAlignedChartControl(
              controlsRight,
              y,
              46f,
              "MACD",
              OPTION_CHART_MACD,
              chartIndicator == PriceChartIndicatorV1.MACD ? WORKSTATION_ACCENT : WORKSTATION_INFO,
              true);
      controlsRight =
          addRightAlignedChartControl(
              controlsRight,
              y,
              52f,
              productLabel("sxb.ui.chart.activity_short", "VOL", "量"),
              OPTION_CHART_VOLUME,
              chartVolumeVisible ? WORKSTATION_ACCENT : WORKSTATION_INFO,
              true);
    }
    if (!quickPeriods) {
      addWorkstationButtonAt(
          controlsRight - 54f,
          y + 4f,
          54f,
          22f,
          chartPeriodText(),
          OPTION_CHART_PERIOD_CYCLE,
          WORKSTATION_INFO,
          WORKSTATION_PANEL_ALT,
          true);
    }

    TooltipMakerAPI chart =
        addWorkstationElement(x + 12f, y + 26f, Math.max(180f, width - 108f), 36f, false, false);
    String watchlistToggleText =
        commodityChart
            ? productLabel("sxb.ui.commodity.chart_real_quote", "REAL QUOTE", "真实报价")
            : watchlistInstrumentIds.contains(selectedInstrumentId)
                ? label("sxb.ui.watchlist.remove", "移除自选")
                : label("sxb.ui.watchlist.add", "加入自选");
    float watchlistToggleWidth = buttonWidthForText(watchlistToggleText, 76f);
    addWorkstationButtonAt(
        x + width - 12f - watchlistToggleWidth,
        y + 28f,
        watchlistToggleWidth,
        22f,
        watchlistToggleText,
        OPTION_WATCHLIST_TOGGLE,
        WORKSTATION_INFO,
        WORKSTATION_PANEL_ALT,
        !commodityChart && selectedInstrumentId != null);
    chart.setParaFontDefault();
    if (commodityChart) {
      buildCommodityChartBody(chart, x, y, width, height);
      return;
    }
    if (!displaySnapshot().isPresent()) {
      chart.addPara(
          label("sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_MUTED,
          6f);
      return;
    }
    CommittedSnapshotV1 current = displaySnapshot().get();
    ensureSelectedMarket(current);
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(current);
    if (!selected.isPresent()) {
      chart.addPara(
          label("sxb.ui.order.no_market", "No committed market is available."),
          WORKSTATION_MUTED,
          6f);
      return;
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles =
        projectedChartCandles(current, instrumentId);
    if (allCandles.isEmpty()) {
      chartViewport = chartViewport.withTotalPoints(0);
      chart.addPara(
          label("sxb.ui.chart.collecting", "Waiting for committed market ticks."),
          WORKSTATION_MUTED,
          4f);
      return;
    }
    ensureChartViewport(instrumentId, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        allCandles.subList(chartViewport.startIndex(), chartViewport.endExclusive());
    PriceChartVerticalBudgetV1 verticalBudget =
        PriceChartVerticalBudgetV1.resolve(
            height, chartIndicator != PriceChartIndicatorV1.NONE, chartVolumeVisible);
    PriceChartRenderSeriesV1 renderSeries = chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 priceRange = chartPriceRange(renderSeries);
    long minimum = priceRange.minimum();
    long maximum = priceRange.maximum();
    boolean flatHistory = renderSeries.minimumRaw() == renderSeries.maximumRaw();
    PriceChartProjectedSeriesV1.CandleV1 headerCandle =
        chartHoveredCandleIndex >= 0 && chartHoveredCandleIndex < visibleCandles.size()
            ? visibleCandles.get(chartHoveredCandleIndex)
            : visibleCandles.get(visibleCandles.size() - 1);
    Price open =
        Price.ofRaw(chartHoveredCandleIndex >= 0 ? chartHoverOpenRaw : headerCandle.open());
    long displayHigh = chartHoveredCandleIndex >= 0 ? chartHoverHighRaw : headerCandle.high();
    long displayLow = chartHoveredCandleIndex >= 0 ? chartHoverLowRaw : headerCandle.low();
    Price close =
        Price.ofRaw(chartHoveredCandleIndex >= 0 ? chartHoverCloseRaw : headerCandle.close());
    float chartHeaderWidth = Math.max(180f, width - 108f);
    addFittedPara(
        chart,
        campaignDateText(headerCandle.endDayId())
            + "  O "
            + priceText(open)
            + "  H "
            + priceText(Price.ofRaw(displayHigh))
            + "  L "
            + priceText(Price.ofRaw(displayLow))
            + "  C "
            + priceText(close)
            + "  "
            + priceChangePercent(open, close),
        WORKSTATION_INFO,
        1f,
        chartHeaderWidth);
    chartReadoutLabel =
        addWorkstationTextAt(
            x + 12f,
            y + verticalBudget.topInset() - 14f,
            WorkstationTextBudgetV1.availableWidth(width, 96f),
            16f,
            chartReadoutText(),
            WORKSTATION_MUTED,
            false);
    if (flatHistory) {
      addWorkstationTextAt(
          x + 24f,
          y + verticalBudget.topInset() + 5f,
          WorkstationTextBudgetV1.availableWidth(width, 148f),
          18f,
          label("sxb.ui.chart.flat_history", "当前只有单一或平坦的已提交样本；K 线保持中性显示。"),
          WORKSTATION_MUTED,
          false);
    }
    chartIndicatorLegendLabel =
        addWorkstationTextAt(
            x + 12f,
            y + height - verticalBudget.bottomInset() - 14f,
            Math.max(160f, width - 120f),
            15f,
            chartIndicatorLegendText(),
            WORKSTATION_INFO,
            false);
    List<LabelAPI> priceLabels = new ArrayList<LabelAPI>(3);
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + 2f,
            96f,
            15f,
            priceText(Price.ofRaw(maximum)),
            WORKSTATION_MUTED,
            false));
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + verticalBudget.primaryPlotHeight() * 0.5f,
            96f,
            15f,
            priceText(Price.ofRaw(minimum + (maximum - minimum) / 2L)),
            WORKSTATION_MUTED,
            false));
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + verticalBudget.primaryPlotHeight() - 15f,
            96f,
            15f,
            priceText(Price.ofRaw(minimum)),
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
    workstationChartVisible = true;
    workstationChartInstrumentId = instrumentId;
    workstationChartX = x;
    workstationChartY = y;
    workstationChartWidth = width;
    workstationChartHeight = height;
  }

  /** 股票交易页只构建共享内容规格和 retained 树；商品旧路径不在股票-only 范围。 */
  private void buildStockPriceChart(float x, float y, float width, float height) {
    clearPriceChartView();
    clearMarketScreenerView();
    clearReadOnlyDataView();
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    List<PriceChartContentV1.ActionV1> actions = priceChartActions(width);
    PriceChartContentV1.ActionV1 watchlistAction = priceChartWatchlistAction();
    workstationChartVisible = false;
    workstationChartInstrumentId = null;
    chartReadoutLabel = null;
    chartIndicatorLegendLabel = null;
    chartAxisLabels = Collections.emptyList();
    chartPriceAxisLabels = Collections.emptyList();
    if (!displaySnapshot().isPresent()) {
      installPriceChartView(
          viewWidth,
          createStockPriceChartView(
              viewWidth,
              viewHeight,
              stockPriceChartBuilder(null, actions, watchlistAction)
                  .emptyMessage(
                      label(
                          "sxb.ui.runtime.unavailable",
                          "The trading service is temporarily unavailable."))
                  .build()));
      return;
    }
    CommittedSnapshotV1 current = displaySnapshot().get();
    ensureSelectedMarket(current);
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(current);
    if (!selected.isPresent()) {
      installPriceChartView(
          viewWidth,
          createStockPriceChartView(
              viewWidth,
              viewHeight,
              stockPriceChartBuilder(null, actions, watchlistAction)
                  .emptyMessage(label("sxb.ui.order.no_market", "当前没有已提交市场。"))
                  .build()));
      return;
    }
    FillStagedCommitMarketStateV1 market = selected.get();
    String instrumentId = market.snapshot().instrumentId();
    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        projectedChartCandles(current, instrumentId);
    if (candles.isEmpty()) {
      chartViewport = chartViewport.withTotalPoints(0);
      installPriceChartView(
          viewWidth,
          createStockPriceChartView(
              viewWidth,
              viewHeight,
              stockPriceChartBuilder(instrumentId, actions, watchlistAction)
                  .emptyMessage(
                      label("sxb.ui.chart.collecting", "Waiting for committed market ticks."))
                  .build()));
      return;
    }
    ensureChartViewport(instrumentId, candles.size());
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        PriceChartOverlayProjectionV1.project(
            instrumentId,
            market.snapshot().dayId(),
            market.snapshot().tick(),
            chartOverlayInputs(current, instrumentId));
    PriceChartContentV1 content =
        stockPriceChartBuilder(instrumentId, actions, watchlistAction)
            .candles(candles)
            .overlays(overlays)
            .eventInputs(chartEventInputs(current, instrumentId))
            .tradeSummaries(chartTradeSummaries(current, instrumentId))
            .initialViewport(chartViewport)
            .initialPriceViewport(chartPriceViewport)
            .build();
    installPriceChartView(viewWidth, createStockPriceChartView(viewWidth, viewHeight, content));
  }

  private void recordChartPeriodChange(PriceChartPeriodV1 next) {
    if (next != null && chartPeriod != null && next != chartPeriod) {
      chartPeriodSlideFrom = chartPeriod;
      chartPeriodSlideStartNanos = System.nanoTime();
    }
  }

  private PriceChartViewV1 createStockPriceChartView(
      int width, int height, PriceChartContentV1 content) {
    PriceChartViewV1 view = new PriceChartViewV1(width, height, content);
    if (chartPeriodSlideFrom != null) {
      int previous = chartPeriodToolbarIndex(chartPeriodSlideFrom);
      int current = chartPeriodToolbarIndex(chartPeriod);
      if (previous >= 0 && current >= 0 && previous != current) {
        view.setLeftSelectionSlide(previous, chartPeriodSlideStartNanos);
      }
      chartPeriodSlideFrom = null;
      chartPeriodSlideStartNanos = Long.MIN_VALUE;
    }
    return view;
  }

  private static int chartPeriodToolbarIndex(PriceChartPeriodV1 period) {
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

  private PriceChartContentV1.BuilderV1 stockPriceChartBuilder(
      String instrumentId,
      List<PriceChartContentV1.ActionV1> actions,
      PriceChartContentV1.ActionV1 watchlistAction) {
    return PriceChartContentV1.builder(priceChartCopy(chartIndicator, instrumentId))
        .mode(
            chartMode == ChartMode.CANDLE
                ? PriceChartContentV1.ModeV1.CANDLE
                : PriceChartContentV1.ModeV1.LINE)
        .indicator(chartIndicator)
        .volumeVisible(chartVolumeVisible)
        .actions(actions)
        .watchlistAction(watchlistAction)
        .leftToolbarCaption(label("sxb.ui.chart.group.period", "K线周期"))
        .rightToolbarCaption(label("sxb.ui.chart.group.controls", "指标 / 显示范围"))
        .helpText(priceChartHelpText())
        .flatHistoryMessage(label("sxb.ui.chart.flat_history", "当前只有单一或平坦的已提交样本；K 线保持中性显示。"))
        .initialViewport(chartViewport)
        .initialPriceViewport(chartPriceViewport)
        .listener(
            new PriceChartContentV1.ViewportListenerV1() {
              @Override
              public void changed(
                  PriceChartViewportV1 horizontal,
                  PriceChartPriceViewportV1 vertical,
                  boolean committed) {
                if (!horizontal.equals(chartViewport)) {
                  chartViewportPreset = null;
                  chartViewport = horizontal;
                }
                chartPriceViewport = vertical;
              }
            });
  }

  private void applyChartViewportPreset(String presetId) {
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
    rebuildWorkstationRegion(WorkstationRegionId.CHART);
  }

  private static PriceChartViewportPresetV1.RangeV1 chartRangeForOption(String presetId) {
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

  private static List<PriceChartTradeSummaryV1.SummaryV1> chartTradeSummaries(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    List<PriceChartTradeSummaryV1.InputV1> inputs =
        new ArrayList<PriceChartTradeSummaryV1.InputV1>();
    for (CashTradingAccountReadViewV1.FillV1 fill : snapshot.account().recentFills()) {
      if (!instrumentId.equals(fill.instrumentId())) {
        continue;
      }
      inputs.add(
          new PriceChartTradeSummaryV1.InputV1(
              fill.fillId(),
              fill.instrumentId(),
              fill.side(),
              fill.gameDay(),
              fill.transactionTick(),
              fill.quantity().units(),
              fill.fillPrice().raw(),
              fill.realizedPnlMinorUnits(),
              fill.positionEffect()));
    }
    return StarsectorPriceChartTradeSummaryProjectionV1.INSTANCE.project(instrumentId, inputs);
  }

  private void buildPriceChartMessage(float x, float y, float width, float height, String message) {
    clearPriceChartView();
    int viewWidth = Math.max(1, Math.round(width));
    int viewHeight = Math.max(1, Math.round(height));
    PriceChartContentV1 content =
        PriceChartContentV1.builder(priceChartCopy(PriceChartIndicatorV1.NONE, null))
            .emptyMessage(message)
            .build();
    installPriceChartView(viewWidth, new PriceChartViewV1(viewWidth, viewHeight, content));
  }

  private void installPriceChartView(int viewWidth, PriceChartViewV1 view) {
    priceChartWidth = viewWidth;
    priceChartView = view;
    priceChartUiRoot = new UiRoot(view);
    for (UiNode target : view.focusTargets()) {
      priceChartUiRoot.registerFocusTarget(target);
    }
    priceChartLayoutDirty = true;
  }

  private void clearPriceChartView() {
    priceChartUiRoot = null;
    priceChartView = null;
    priceChartLayoutDirty = false;
    priceChartWidth = 0;
  }

  private List<PriceChartContentV1.ActionV1> priceChartActions(float width) {
    List<PriceChartContentV1.ActionV1> actions = new ArrayList<PriceChartContentV1.ActionV1>();
    boolean quickPeriods = width >= 900f;
    if (quickPeriods) {
      PriceChartPeriodV1[] periods = {
        PriceChartPeriodV1.DAY,
        PriceChartPeriodV1.WEEK,
        PriceChartPeriodV1.MONTH,
        PriceChartPeriodV1.YEAR
      };
      for (PriceChartPeriodV1 period : periods) {
        actions.add(
            priceChartAction(
                OPTION_CHART_PERIOD_PREFIX + period.name(),
                chartQuickPeriodText(period),
                true,
                chartPeriod == period,
                chartPeriod == period
                    ? PriceChartContentV1.ToneV1.ACCENT
                    : PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.LEFT,
                () -> buttonPressed(OPTION_CHART_PERIOD_PREFIX + period.name())));
      }
    }
    actions.add(
        priceChartAction(
            OPTION_CHART_MODE_CYCLE,
            chartMode == ChartMode.CANDLE
                ? label("sxb.ui.chart.candle", "K线")
                : label("sxb.ui.chart.line", "折线"),
            true,
            false,
            PriceChartContentV1.ToneV1.INFO,
            PriceChartContentV1.AlignmentV1.RIGHT,
            () -> buttonPressed(OPTION_CHART_MODE_CYCLE)));
    actions.add(
        priceChartAction(
            OPTION_CHART_FOLLOW,
            label("sxb.ui.chart.follow", "最新"),
            chartViewport.canPanNewer(),
            chartViewport.isAtLatest(),
            chartViewport.isAtLatest()
                ? PriceChartContentV1.ToneV1.MUTED
                : PriceChartContentV1.ToneV1.ACCENT,
            PriceChartContentV1.AlignmentV1.RIGHT,
            () -> buttonPressed(OPTION_CHART_FOLLOW)));
    actions.add(chartRangeAction(OPTION_CHART_RANGE_1M, "1M", "1月"));
    actions.add(chartRangeAction(OPTION_CHART_RANGE_3M, "3M", "3月"));
    actions.add(chartRangeAction(OPTION_CHART_RANGE_1Y, "1Y", "1年"));
    actions.add(chartRangeAction(OPTION_CHART_RANGE_ALL, "ALL", "全部"));
    actions.add(
        priceChartAction(
            OPTION_CHART_RESET,
            label("sxb.ui.chart.reset", "复位"),
            true,
            false,
            PriceChartContentV1.ToneV1.MUTED,
            PriceChartContentV1.AlignmentV1.RIGHT,
            () -> buttonPressed(OPTION_CHART_RESET)));
    boolean compactIndicatorControls = width < 1080f;
    if (compactIndicatorControls) {
      actions.add(
          priceChartAction(
              OPTION_CHART_INDICATOR_CYCLE,
              chartIndicatorText(),
              true,
              chartIndicator != PriceChartIndicatorV1.NONE,
              chartIndicator == PriceChartIndicatorV1.NONE
                  ? PriceChartContentV1.ToneV1.INFO
                  : PriceChartContentV1.ToneV1.ACCENT,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(OPTION_CHART_INDICATOR_CYCLE)));
    } else {
      actions.add(
          priceChartAction(
              OPTION_CHART_KDJ,
              "KDJ",
              true,
              chartIndicator == PriceChartIndicatorV1.KDJ,
              chartIndicator == PriceChartIndicatorV1.KDJ
                  ? PriceChartContentV1.ToneV1.ACCENT
                  : PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(OPTION_CHART_KDJ)));
      actions.add(
          priceChartAction(
              OPTION_CHART_MACD,
              "MACD",
              true,
              chartIndicator == PriceChartIndicatorV1.MACD,
              chartIndicator == PriceChartIndicatorV1.MACD
                  ? PriceChartContentV1.ToneV1.ACCENT
                  : PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(OPTION_CHART_MACD)));
      actions.add(
          priceChartAction(
              OPTION_CHART_VOLUME,
              productLabel("sxb.ui.chart.activity_short", "VOL", "量"),
              true,
              chartVolumeVisible,
              chartVolumeVisible
                  ? PriceChartContentV1.ToneV1.ACCENT
                  : PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(OPTION_CHART_VOLUME)));
    }
    if (!quickPeriods) {
      actions.add(
          priceChartAction(
              OPTION_CHART_PERIOD_CYCLE,
              chartPeriodText(),
              true,
              false,
              PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(OPTION_CHART_PERIOD_CYCLE)));
    }
    return actions;
  }

  private PriceChartContentV1.ActionV1 chartRangeAction(
      String id, String englishLabel, String chineseLabel) {
    boolean selected = id.equals(chartViewportPreset);
    return priceChartAction(
        id,
        productLabel(
            "sxb.ui.chart." + id.substring(OPTION_CHART_RANGE_PREFIX.length()),
            englishLabel,
            chineseLabel),
        true,
        selected,
        selected ? PriceChartContentV1.ToneV1.ACCENT : PriceChartContentV1.ToneV1.MUTED,
        PriceChartContentV1.AlignmentV1.RIGHT,
        () -> buttonPressed(id));
  }

  private PriceChartContentV1.ActionV1 priceChartWatchlistAction() {
    if (STOCK_ONLY_PRODUCT_SCOPE && isCommodityWorkspaceActive()) {
      return null;
    }
    String text =
        watchlistInstrumentIds.contains(selectedInstrumentId)
            ? label("sxb.ui.watchlist.remove", "移除自选")
            : label("sxb.ui.watchlist.add", "加入自选");
    return priceChartAction(
        OPTION_WATCHLIST_TOGGLE,
        text,
        selectedInstrumentId != null,
        false,
        PriceChartContentV1.ToneV1.INFO,
        PriceChartContentV1.AlignmentV1.RIGHT,
        () -> buttonPressed(OPTION_WATCHLIST_TOGGLE));
  }

  private static PriceChartContentV1.ActionV1 priceChartAction(
      final String id,
      String label,
      boolean enabled,
      boolean selected,
      PriceChartContentV1.ToneV1 tone,
      PriceChartContentV1.AlignmentV1 alignment,
      Runnable activation) {
    return new PriceChartContentV1.ActionV1(
        id, label, enabled, selected, tone, alignment, activation);
  }

  private PriceChartContentV1.CopyV1 priceChartCopy(
      final PriceChartIndicatorV1 indicator, final String instrumentId) {
    return new PriceChartContentV1.CopyV1() {
      @Override
      public String instrumentName() {
        return instrumentId == null ? "" : instrumentDisplayName(instrumentId);
      }

      @Override
      public String periodLabel() {
        return chartPeriodText();
      }

      @Override
      public String openLabel() {
        return productLabel("sxb.ui.chart.open_short", "O", "开");
      }

      @Override
      public String highLabel() {
        return productLabel("sxb.ui.chart.high_short", "H", "高");
      }

      @Override
      public String lowLabel() {
        return productLabel("sxb.ui.chart.low_short", "L", "低");
      }

      @Override
      public String closeLabel() {
        return productLabel("sxb.ui.chart.close_short", "C", "收");
      }

      @Override
      public String volumeLabel() {
        return productLabel("sxb.ui.chart.volume_short", "VOL", "量");
      }

      @Override
      public String previousCloseLabel() {
        return productLabel("sxb.ui.chart.previous_close", "PREV", "昨收");
      }

      @Override
      public String tradeProfitLabel() {
        return productLabel("sxb.ui.chart.trade_profit", "PnL", "盈亏");
      }

      @Override
      public String tradeHoldingLabel() {
        return productLabel("sxb.ui.chart.trade_holding", "QTY", "持仓");
      }

      @Override
      public String axisPercentLabel(long referenceRaw, long priceRaw) {
        if (referenceRaw <= 0L) {
          return "-";
        }
        return priceChangePercent(Price.ofRaw(referenceRaw), Price.ofRaw(priceRaw));
      }

      @Override
      public String tradePnlLabel(long realizedPnlMinorUnits) {
        return signedMoney(realizedPnlMinorUnits);
      }

      @Override
      public String tradeReturnLabel(long realizedPnlMinorUnits, long costMinorUnits) {
        return signedReturnPercent(realizedPnlMinorUnits, costMinorUnits);
      }

      @Override
      public String tradeQuantityLabel(long quantityUnits) {
        return String.format(Locale.ROOT, "%,d", quantityUnits)
            + " "
            + productLabel("sxb.ui.position.shares", "shares", "股");
      }

      @Override
      public String tradeMoreLabel(int count) {
        return String.format(Locale.ROOT, label("sxb.ui.chart.more_trades", "+%d 笔"), count);
      }

      @Override
      public String tradeLaneLabel() {
        return productLabel("sxb.ui.chart.trade_lane", "ROUND TRIPS", "回合泳道");
      }

      @Override
      public String tradeLaneCountLabel(int count) {
        return String.format(Locale.ROOT, label("sxb.ui.chart.trade_lane_count", "%d 笔"), count);
      }

      @Override
      public String volumeValueLabel(long volumeUnits) {
        return volumeUnits > 0L ? String.format(Locale.ROOT, "%,d", volumeUnits) : "-";
      }

      @Override
      public List<PriceChartContentV1.LabelPartV1> volumeLegendParts(
          PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return null;
        }
        List<PriceChartContentV1.LabelPartV1> parts =
            new ArrayList<PriceChartContentV1.LabelPartV1>();
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                productLabel("sxb.ui.chart.volume_short", "VOL", "量") + " ",
                PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                volumeValueLabel(frame.headerCandle().volumeUnits()),
                PriceChartContentV1.ToneV1.TEXT));
        parts.add(new PriceChartContentV1.LabelPartV1("   MA5 ", PriceChartContentV1.ToneV1.MA5));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                optionalVolumeValue(frame.volumeMovingAverage5Units()),
                PriceChartContentV1.ToneV1.MA5));
        parts.add(new PriceChartContentV1.LabelPartV1("   MA10 ", PriceChartContentV1.ToneV1.MA10));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                optionalVolumeValue(frame.volumeMovingAverage10Units()),
                PriceChartContentV1.ToneV1.MA10));
        return parts;
      }

      @Override
      public String ohlcHeader(PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return "";
        }
        return campaignDateText(frame.headerCandle().endDayId())
            + "  "
            + label("sxb.ui.chart.open", "开盘")
            + " "
            + priceText(Price.ofRaw(frame.headerOpen()))
            + "  "
            + label("sxb.ui.chart.high", "最高")
            + " "
            + priceText(Price.ofRaw(frame.headerHigh()))
            + "  "
            + label("sxb.ui.chart.low", "最低")
            + " "
            + priceText(Price.ofRaw(frame.headerLow()))
            + "  "
            + label("sxb.ui.chart.close", "最新")
            + " "
            + priceText(Price.ofRaw(frame.headerClose()))
            + "  "
            + priceChangePercent(Price.ofRaw(frame.headerOpen()), Price.ofRaw(frame.headerClose()));
      }

      @Override
      public String readout(PriceChartContentV1.FrameV1 frame) {
        PriceChartRenderSeriesV1 series = frame.renderSeries();
        return new StringBuilder("MA5 ")
            .append(lastIndicatorValue(series.movingAverage5(), true))
            .append("   MA10 ")
            .append(lastIndicatorValue(series.movingAverage10(), true))
            .append("   MA20 ")
            .append(lastIndicatorValue(series.movingAverage20(), true))
            .toString();
      }

      @Override
      public String indicatorLegend(PriceChartContentV1.FrameV1 frame) {
        if (indicator == PriceChartIndicatorV1.NONE) {
          return "";
        }
        PriceChartRenderSeriesV1 series = frame.renderSeries();
        if (indicator == PriceChartIndicatorV1.MACD && series.macd() != null) {
          return "MACD(12,26,9)  DIF "
              + lastIndicatorValue(series.macd().dif(), true)
              + "   DEA "
              + lastIndicatorValue(series.macd().dea(), true)
              + "   HIST "
              + lastIndicatorValue(series.macd().histogram(), true);
        }
        if (indicator == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
          return "KDJ(9,3,3)  K "
              + lastIndicatorValue(series.kdj().k(), false)
              + "   D "
              + lastIndicatorValue(series.kdj().d(), false)
              + "   J "
              + lastIndicatorValue(series.kdj().j(), false);
        }
        return "";
      }

      @Override
      public List<PriceChartContentV1.LabelPartV1> ohlcHeaderParts(
          PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return null;
        }
        PriceChartContentV1.ToneV1 changeTone =
            chartChangeTone(frame.headerClose() - frame.headerOpen());
        List<PriceChartContentV1.LabelPartV1> parts =
            new ArrayList<PriceChartContentV1.LabelPartV1>();
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                campaignDateText(frame.headerCandle().endDayId()) + "  ",
                PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                label("sxb.ui.chart.open", "开盘") + " ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                priceText(Price.ofRaw(frame.headerOpen())) + "  ", changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                label("sxb.ui.chart.high", "最高") + " ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                priceText(Price.ofRaw(frame.headerHigh())) + "  ", changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                label("sxb.ui.chart.low", "最低") + " ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                priceText(Price.ofRaw(frame.headerLow())) + "  ", changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                label("sxb.ui.chart.close", "最新") + " ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                priceText(Price.ofRaw(frame.headerClose())) + "  ", changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                priceChangePercent(
                    Price.ofRaw(frame.headerOpen()), Price.ofRaw(frame.headerClose())),
                changeTone));
        return parts;
      }

      @Override
      public List<PriceChartContentV1.LabelPartV1> readoutParts(PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return null;
        }
        PriceChartRenderSeriesV1 series = frame.renderSeries();
        List<PriceChartContentV1.LabelPartV1> parts =
            new ArrayList<PriceChartContentV1.LabelPartV1>();
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "MA5 " + lastIndicatorValue(series.movingAverage5(), true),
                PriceChartContentV1.ToneV1.MA5));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "   MA10 " + lastIndicatorValue(series.movingAverage10(), true),
                PriceChartContentV1.ToneV1.MA10));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "   MA20 " + lastIndicatorValue(series.movingAverage20(), true),
                PriceChartContentV1.ToneV1.MA20));
        return parts;
      }

      @Override
      public List<PriceChartContentV1.LabelPartV1> indicatorLegendParts(
          PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return null;
        }
        PriceChartRenderSeriesV1 series = frame.renderSeries();
        List<PriceChartContentV1.LabelPartV1> parts =
            new ArrayList<PriceChartContentV1.LabelPartV1>();
        if (indicator == PriceChartIndicatorV1.MACD && series.macd() != null) {
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "MACD(12,26,9)  ", PriceChartContentV1.ToneV1.MUTED));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "DIF " + lastIndicatorValue(series.macd().dif(), true) + "   ",
                  PriceChartContentV1.ToneV1.MA5));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "DEA " + lastIndicatorValue(series.macd().dea(), true) + "   ",
                  PriceChartContentV1.ToneV1.MA10));
          PriceChartContentV1.ToneV1 histTone =
              chartChangeTone(lastRawValue(series.macd().histogram()));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "MACD " + lastIndicatorValue(series.macd().histogram(), true), histTone));
          return parts;
        }
        if (indicator == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "KDJ(9,3,3)  ", PriceChartContentV1.ToneV1.MUTED));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "K " + lastIndicatorValue(series.kdj().k(), false) + "   ",
                  PriceChartContentV1.ToneV1.MA5));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "D " + lastIndicatorValue(series.kdj().d(), false) + "   ",
                  PriceChartContentV1.ToneV1.MA10));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "J " + lastIndicatorValue(series.kdj().j(), false),
                  PriceChartContentV1.ToneV1.MA20));
          return parts;
        }
        return parts;
      }

      @Override
      public String volumeLegend(PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return "";
        }
        return productLabel("sxb.ui.chart.volume_short", "VOL", "量")
            + " "
            + volumeValueLabel(frame.headerCandle().volumeUnits());
      }

      @Override
      public String priceLabel(long raw) {
        return priceText(Price.ofRaw(raw));
      }

      @Override
      public String dateLabel(long dayId, long tick) {
        return campaignDateText(dayId);
      }

      @Override
      public String overlayLabel(PriceChartOverlayProjectionV1.Kind kind, long priceRaw) {
        String name;
        switch (kind) {
          case CURRENT_PRICE:
            name = label("sxb.ui.chart.overlay.latest", "最新");
            break;
          case POSITION_COST:
            name = label("sxb.ui.chart.overlay.cost", "持仓均价");
            break;
          case LIQUIDATION:
            name = label("sxb.ui.chart.overlay.liquidation", "强平");
            break;
          case STOP_TRIGGER:
            name = label("sxb.ui.chart.overlay.stop", "止损");
            break;
          case TAKE_PROFIT:
            name = label("sxb.ui.chart.overlay.take_profit", "止盈");
            break;
          case LIMIT_BUY:
            name = label("sxb.ui.chart.overlay.limit_buy", "限价买");
            break;
          case LIMIT_SELL:
            name = label("sxb.ui.chart.overlay.limit_sell", "限价卖");
            break;
          default:
            return "";
        }
        return name + " " + priceText(Price.ofRaw(priceRaw));
      }
    };
  }

  private static PriceChartContentV1.ToneV1 chartChangeTone(long change) {
    if (change > 0L) {
      return PriceChartContentV1.ToneV1.POSITIVE;
    }
    if (change < 0L) {
      return PriceChartContentV1.ToneV1.NEGATIVE;
    }
    return PriceChartContentV1.ToneV1.TEXT;
  }

  private static long lastRawValue(List<OptionalLong> values) {
    if (values == null) {
      return 0L;
    }
    for (int index = values.size() - 1; index >= 0; index--) {
      OptionalLong value = values.get(index);
      if (value != null && value.isPresent()) {
        return value.getAsLong();
      }
    }
    return 0L;
  }

  private String priceChartHelpText() {
    return chartPeriodText()
        + "  |  "
        + label("sxb.ui.chart.help", "Ctrl+滚轮 双轴 · Shift+滚轮 X轴 · 滚轮 Y轴 · 拖动");
  }

  /** 商品图表只消费 Rust 已提交日线；没有日线时显示收集状态并保持空白。 */
  private void buildCommodityChartBody(
      TooltipMakerAPI chart, float x, float y, float width, float height) {
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = selectedCommodityQuote();
    if (!selected.isPresent()) {
      chart.addPara(
          productQuoteReadError == null
              ? productLabel(
                  "sxb.ui.commodity.collecting",
                  "Collecting real commodity quotes. No synthetic chart is shown.",
                  "正在收集真实商品报价，不显示合成图表。")
              : productQuoteReadError,
          WORKSTATION_MUTED,
          4f);
      workstationChartVisible = false;
      workstationChartInstrumentId = null;
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 quote = selected.get();
    String chartIdentity = "commodity:" + quote.key().identity();
    addFittedPara(
        chart,
        commodityDisplayName(quote.key())
            + "  "
            + commodityTickText(quote.gameDay(), quote.tick())
            + "     "
            + productLabel("sxb.ui.commodity.chart_real_quote", "REAL QUOTE", "真实报价"),
        WORKSTATION_TEXT,
        0f);
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = projectedCommodityCandles(quote.key());
    if (allCandles.isEmpty()) {
      chartViewport = chartViewport.withTotalPoints(0);
      chart.addPara(
          productLabel(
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
              productLabel("sxb.ui.commodity.chart_zero_bars", "DAILY BARS 0", "日线 0"),
              WORKSTATION_MUTED,
              false);
      chartIndicatorLegendLabel = null;
      chartAxisLabels = Collections.emptyList();
      workstationChartVisible = false;
      workstationChartInstrumentId = null;
      return;
    }
    ensureChartViewport(chartIdentity, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        allCandles.subList(chartViewport.startIndex(), chartViewport.endExclusive());
    if (visibleCandles.isEmpty()) {
      workstationChartVisible = false;
      workstationChartInstrumentId = null;
      return;
    }
    PriceChartVerticalBudgetV1 verticalBudget =
        PriceChartVerticalBudgetV1.resolve(height, false, false);
    PriceChartRenderSeriesV1 series = chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 priceRange = chartPriceRange(series);
    long minimum = priceRange.minimum();
    long maximum = priceRange.maximum();
    PriceChartProjectedSeriesV1.CandleV1 latest = allCandles.get(allCandles.size() - 1);
    Price open =
        chartHoveredCandleIndex >= 0 ? Price.ofRaw(chartHoverOpenRaw) : Price.ofRaw(latest.open());
    long displayHigh = chartHoveredCandleIndex >= 0 ? chartHoverHighRaw : latest.high();
    long displayLow = chartHoveredCandleIndex >= 0 ? chartHoverLowRaw : latest.low();
    Price close =
        chartHoveredCandleIndex >= 0
            ? Price.ofRaw(chartHoverCloseRaw)
            : Price.ofRaw(latest.close());
    PriceChartProjectedSeriesV1.CandleV1 headerCandle =
        chartHoveredCandleIndex >= 0 && chartHoveredCandleIndex < visibleCandles.size()
            ? visibleCandles.get(chartHoveredCandleIndex)
            : latest;
    addFittedPara(
        chart,
        campaignDateText(headerCandle.endDayId())
            + "  "
            + label("sxb.ui.chart.open", "OPEN")
            + " "
            + priceText(open)
            + "   "
            + label("sxb.ui.chart.high", "HIGH")
            + " "
            + priceText(Price.ofRaw(displayHigh))
            + "   "
            + label("sxb.ui.chart.low", "LOW")
            + " "
            + priceText(Price.ofRaw(displayLow))
            + "   "
            + label("sxb.ui.chart.close", "LAST")
            + " "
            + priceText(close)
            + "   "
            + priceChangePercent(open, close)
            + "   "
            + productLabel("sxb.ui.commodity.daily_bars", "DAILY BARS", "日线")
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
            chartReadoutText(),
            WORKSTATION_MUTED,
            false);
    chartIndicatorLegendLabel =
        addWorkstationTextAt(
            x + 12f,
            y + height - verticalBudget.bottomInset() - 14f,
            Math.max(160f, width - 120f),
            15f,
            chartIndicatorLegendText(),
            WORKSTATION_INFO,
            false);
    List<LabelAPI> priceLabels = new ArrayList<LabelAPI>(3);
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + 2f,
            96f,
            15f,
            priceText(Price.ofRaw(maximum)),
            WORKSTATION_MUTED,
            false));
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + verticalBudget.primaryPlotHeight() * 0.5f,
            96f,
            15f,
            priceText(Price.ofRaw(minimum + (maximum - minimum) / 2L)),
            WORKSTATION_MUTED,
            false));
    priceLabels.add(
        addWorkstationTextAt(
            x + width - 104f,
            y + verticalBudget.topInset() + verticalBudget.primaryPlotHeight() - 15f,
            96f,
            15f,
            priceText(Price.ofRaw(minimum)),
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
    workstationChartVisible = true;
    workstationChartInstrumentId = chartIdentity;
    workstationChartX = x;
    workstationChartY = y;
    workstationChartWidth = width;
    workstationChartHeight = height;
  }

  private void buildWorkstationTicket(float x, float y, float width, float height) {
    clearStaleInspectorView();
    clearTradingInspectorView();
    if (isCommodityWorkspaceActive()) {
      buildCommodityTicket(x, y, width, height);
      return;
    }
    Optional<CommittedSnapshotV1> displayed = displaySnapshot();
    if (!displayed.isPresent()) {
      TooltipMakerAPI ticket = addWorkstationElement(x, y, width, height, false, false);
      ticket.addPara(
          label(
              "sxb.ui.order.runtime_unavailable",
              "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          10f);
      return;
    }
    CommittedSnapshotV1 current = displayed.get();
    if (isRuntimeViewStale()) {
      buildStaleInspectorView(width, height, current);
      return;
    }
    if (navigation.current() == WorkspaceId.MARKETS) {
      buildMarketInspectorView(width, height, current);
      return;
    }
    if (isSecondaryWorkspace(navigation.current())) {
      buildSecondaryWorkspaceSide(navigation.current(), x, y, width, height, current);
      return;
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(current);
    if (!market.isPresent()) {
      TooltipMakerAPI ticket = addWorkstationElement(x, y, width, height, false, false);
      ticket.addPara(
          label("sxb.ui.order.no_market", "No committed market is available."),
          WORKSTATION_MUTED,
          10f);
      return;
    }
    if (navigation.current() == WorkspaceId.ACCOUNT) {
      buildAccountActionTicket(width, height, current);
      return;
    }
    buildTradeTicket(width, height, current, market.get());
  }

  /** 商品票据只从已提交 quote/book 构造，提交前必须经过 Rust preview 和确认。 */
  private void buildCommodityTicket(float x, float y, float width, float height) {
    TooltipMakerAPI ticket = addWorkstationElement(x, y, width, height, false, false);
    ticket.setParaSmallOrbitron();
    ticket.addPara(
        productLabel("sxb.ui.commodity.ticket.title", "COMMODITY DETAIL", "商品详情"),
        WORKSTATION_MUTED,
        0f);
    ticket.setParaFontDefault();
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = selectedCommodityQuote();
    if (!selected.isPresent()) {
      ticket.addPara(
          productQuoteReadError == null
              ? productLabel(
                  "sxb.ui.commodity.collecting", "Collecting real commodity quotes.", "正在收集真实商品报价。")
              : productQuoteReadError,
          WORKSTATION_ACCENT,
          8f);
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 quote = selected.get();
    ticket.addPara(commodityDisplayName(quote.key()), WORKSTATION_ACCENT, 1f);
    ticket.addPara(
        productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
            + "  "
            + commodityTickText(quote.gameDay(), quote.tick())
            + "\n"
            + productLabel("sxb.ui.runtime.bid", "BID", "买价")
            + "  "
            + optionalPriceText(quote.bidRaw())
            + "   "
            + productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
            + "  "
            + optionalPriceText(quote.askRaw())
            + "\n"
            + productLabel("sxb.ui.commodity.mid", "MID", "中间价")
            + "  "
            + priceText(Price.ofRaw(quote.midRaw())),
        WORKSTATION_TEXT,
        4f);
    ticket.addPara(
        productLabel("sxb.ui.commodity.quantity", "QUANTITY", "数量")
            + "  "
            + commodityQuantityDraft
            + "   "
            + productLabel("sxb.ui.commodity.mode", "MODE", "模式")
            + "  "
            + productLabel("sxb.ui.commodity.cash_settled", "CASH-SETTLED", "现金结算"),
        WORKSTATION_MUTED,
        4f);
    Optional<LiveRuntimeClientV1.CommodityBookPositionV1> position = selectedCommodityPosition();
    if (position.isPresent()) {
      LiveRuntimeClientV1.CommodityCashContractViewV1 contract = position.get().contract();
      ticket.addPara(
          productLabel("sxb.ui.commodity.position", "LONG POSITION", "多头持仓")
              + "  "
              + position.get().quantity().units()
              + "  "
              + productLabel("sxb.ui.commodity.entry", "ENTRY", "开仓")
              + "  "
              + priceText(position.get().entryPrice())
              + "  "
              + productLabel("sxb.ui.commodity.expiry", "EXPIRY", "到期")
              + "  "
              + StarsectorCampaignTime.gameDate(contract.expiryGameDay())
              + "  "
              + productLabel("sxb.ui.commodity.multiplier", "MULT", "乘数")
              + "  "
              + contract.multiplierUnits().units(),
          WORKSTATION_TEXT,
          5f);
    } else if (commodityBookReadError != null) {
      ticket.addPara(commodityBookReadError, WORKSTATION_MUTED, 5f);
    }
    if (commodityPreview.isPresent()) {
      LiveRuntimeClientV1.CommodityTradePreviewV1 preview = commodityPreview.get();
      ticket.addPara(
          (commodityPreviewClose
                  ? productLabel(
                      "sxb.ui.commodity.close_preview", "FIFO CLOSE PREVIEW", "FIFO 平仓预览")
                  : productLabel("sxb.ui.commodity.open_preview", "LONG OPEN PREVIEW", "多头开仓预览"))
              + "  "
              + productLabel("sxb.ui.commodity.notional", "NOTIONAL", "名义金额")
              + " "
              + money(preview.notional().minorUnits())
              + "\n"
              + productLabel("sxb.ui.commodity.fee", "FEE", "手续费")
              + " "
              + money(preview.fee().minorUnits())
              + "   "
              + productLabel("sxb.ui.commodity.margin_delta", "MARGIN", "保证金变化")
              + " "
              + signedMoney(preview.marginDelta().minorUnits())
              + "\n"
              + productLabel("sxb.ui.commodity.cash_delta", "CASH", "现金变化")
              + " "
              + signedMoney(preview.cashDelta().minorUnits())
              + "   "
              + productLabel("sxb.ui.commodity.realized_pnl", "P&L", "已实现盈亏")
              + " "
              + signedMoney(preview.realizedPnl().minorUnits())
              + "\n"
              + productLabel("sxb.ui.commodity.required_cash", "REQUIRED CASH", "所需现金")
              + " "
              + money(preview.requiredCash().minorUnits())
              + "   "
              + (preview.sufficientCash()
                  ? productLabel("sxb.ui.commodity.sufficient", "AVAILABLE", "充足")
                  : productLabel("sxb.ui.commodity.insufficient", "INSUFFICIENT", "不足")),
          WORKSTATION_INFO,
          5f);
      ticket.addButton(
          productLabel("sxb.ui.commodity.confirm_action", "CONFIRM", "确认"),
          OPTION_COMMODITY_CONFIRM,
          WORKSTATION_BUY,
          new Color(24, 48, 34),
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
      ticket.addButton(
          productLabel("sxb.ui.commodity.cancel_action", "CANCEL REVIEW", "取消复核"),
          OPTION_COMMODITY_CANCEL_DRAFT,
          WORKSTATION_MUTED,
          WORKSTATION_PANEL_ALT,
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
    } else {
      ticket.addButton(
          productLabel("sxb.ui.commodity.edit_quantity", "EDIT QUANTITY", "编辑数量"),
          OPTION_COMMODITY_QUANTITY_EDIT,
          WORKSTATION_ACCENT,
          WORKSTATION_PANEL_ALT,
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
      ticket.addButton(
          productLabel("sxb.ui.commodity.preview_open", "PREVIEW LONG OPEN", "预览多头开仓"),
          OPTION_COMMODITY_PREVIEW_OPEN,
          WORKSTATION_BUY,
          new Color(24, 48, 34),
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
      if (position.isPresent()) {
        ticket.addButton(
            productLabel("sxb.ui.commodity.preview_close", "PREVIEW FIFO CLOSE", "预览 FIFO 平仓"),
            OPTION_COMMODITY_PREVIEW_CLOSE,
            WORKSTATION_SELL,
            new Color(48, 24, 25),
            Alignment.LMID,
            CutStyle.NONE,
            Math.max(100f, width - 18f),
            22f,
            2f);
      }
    }
    if (commodityActionMessage != null) {
      ticket.addPara(
          commodityActionMessage,
          commodityActionMessageError ? WORKSTATION_SELL : WORKSTATION_MUTED,
          5f);
    }
    ticket.addPara(
        productLabel(
            "sxb.ui.commodity.cash_settlement_note",
            "This is a cash-settled contract. No physical commodity is delivered.",
            "这是现金结算合约，不交付实物商品。"),
        WORKSTATION_MUTED,
        4f);
    ticket.addPara(
        productLabel(
            "sxb.ui.commodity.no_volume",
            "No volume is displayed for this quote stream.",
            "该报价流不显示成交量。"),
        WORKSTATION_MUTED,
        4f);
    if (width < 260f) {
      ticket.addPara(
          productLabel(
              "sxb.ui.commodity.compact_hint",
              "Select another commodity from the market list.",
              "请从商品列表选择其他商品。"),
          WORKSTATION_MUTED,
          4f);
    }
  }

  /**
   * 只在实际票据输入或已提交市场证据变化时请求一次保证金预览。
   *
   * <p>滑杆拖动过程不触发 JNI；松开后的区域重建才会进入该缓存检查。
   */
  private void ensureMarginPreviewForTicket(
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
  private long marginMaximumBuyQuantity(
      CommittedSnapshotV1 current, FillStagedCommitMarketStateV1 market) {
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
      long probeQuantity = OrderQuantityRulesV1.minimumQuantity(OrderSide.BUY, lotSize);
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
  private static long boundedMaximumBuyQuantity(long rawMaximumUnits, long lotSize) {
    long capped =
        Math.min(TerminalTradingSettingsV1.MAX_ORDER_QUANTITY, Math.max(0L, rawMaximumUnits));
    return OrderQuantityRulesV1.maximumBuyQuantity(capped, Math.max(1L, lotSize));
  }

  private void buildTradeTicket(
      float width,
      float height,
      CommittedSnapshotV1 current,
      FillStagedCommitMarketStateV1 market) {
    Map<String, PositionAggregate> positionAggregates = aggregatePositions(current.positionLots());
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
    List<OrderV2> activeBatches = activeAutoBatchOrders(current, instrumentId);
    long ticketQuantity = 0L;
    try {
      ticketQuantity = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
    } catch (IllegalArgumentException ignored) {
      // 草稿无效时只禁用主操作，不在布局阶段抛错。
    }
    Optional<CashBuyReservationEstimatorV1.EstimateV1> cashReservation =
        cashReservationEstimate(market, ticketQuantity);
    boolean insufficientCashForTicket =
        cashReservation.isPresent()
            && cashReservation.get().total().minorUnits() > ticketSpendableCashMinorUnits(current);
    ensureTicketQuantityLot(market);
    ensureMarginPreviewForTicket(current, market);
    boolean marginEligible =
        tradingSettings.marginLongEnabled()
            && ticketSide == TicketSide.BUY
            && ticketMode != TicketMode.STOP
            && ticketFinancing != TicketFinancing.SHORT_CLOSE;
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    if (!compactHeight) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              label("sxb.ui.ticket.order_ticket", "ORDER TICKET").toUpperCase(Locale.ROOT)));
    }
    blocks.add(
        TradingFormContentV1.row(
            28,
            6,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.BODY,
                TradingFormContentV1.ToneV1.TEXT,
                instrumentDisplayName(instrumentId),
                4f,
                100,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.VALUE,
                TradingFormContentV1.ToneV1.ACCENT,
                priceText(market.snapshot().cleanMark()),
                1.4f,
                70,
                UiTextAlignment.RIGHT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            label("sxb.ui.runtime.bid", "BID")
                + " "
                + priceText(market.snapshot().bid())
                + "  "
                + label("sxb.ui.runtime.ask", "ASK")
                + " "
                + priceText(market.snapshot().ask())
                + "  "
                + label("sxb.ui.runtime.spread", "SPREAD")
                + " "
                + bidAskSpreadText(market)
                + "  "
                + (marginEligible && ticketFinancing == TicketFinancing.MARGIN_LONG
                    ? label("sxb.ui.runtime.available_margin", "可用保证金")
                        + " "
                        + ticketAvailableMarginText(current)
                    : label("sxb.ui.runtime.cash_free", "可用现金")
                        + " "
                        + ticketSpendableCashText(current))));
    if (marginEligible && ticketFinancing == TicketFinancing.MARGIN_LONG) {
      long maximumBuyQuantity =
          boundedMaximumBuyQuantity(
              ticketMarginPreview == null ? 0L : ticketMarginPreview.maxBuyQuantity().units(),
              activeLotSize());
      String marginLine =
          ticketMarginPreview == null
              ? label("sxb.ui.runtime.reserved", "Reserved")
                  + " "
                  + money(current.account().orderReserved().minorUnits())
              : label("sxb.ui.ticket.initial_margin", "IM")
                  + " "
                  + money(ticketMarginPreview.estimatedInitialMargin().minorUnits())
                  + "  "
                  + label("sxb.ui.ticket.max_buy", "MAX")
                  + " "
                  + maximumBuyQuantity
                  + "  "
                  + label("sxb.ui.ticket.liquidation", "LIQ")
                  + " "
                  + ticketMarginPreview
                      .estimatedLiquidationPrice()
                      .map(TradingTerminalDialogPlugin::priceText)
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
              label("sxb.ui.runtime.reserved", "Reserved")
                  + " "
                  + money(current.account().orderReserved().minorUnits())));
    }
    int quoteEnd = blocks.size();

    blocks.add(
        TradingFormContentV1.row(
            30,
            5,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-buy",
                    label("sxb.ui.ticket.long", "Long"),
                    true,
                    ticketSide == TicketSide.BUY,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    () -> buttonPressed(OPTION_TICKET_BUY)),
                1f),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-sell",
                    label("sxb.ui.ticket.short", "Short"),
                    tradingSettings.shortSellingEnabled(),
                    ticketSide == TicketSide.SELL,
                    TradingFormContentV1.ToneV1.NEGATIVE,
                    () -> buttonPressed(OPTION_TICKET_SELL)),
                1f)));
    MarginLeverageV1 effectiveLeverage = effectiveTicketMarginLeverage();
    String financingText;
    if (ticketFinancing == TicketFinancing.SHORT_OPEN) {
      financingText = label("sxb.ui.ticket.financing.short", "SHORT");
    } else if (ticketFinancing == TicketFinancing.SHORT_CLOSE) {
      financingText = label("sxb.ui.ticket.financing.cover", "COVER");
    } else if (marginEligible && ticketFinancing == TicketFinancing.MARGIN_LONG) {
      financingText =
          label("sxb.ui.ticket.financing.margin", "MARGIN")
              + " "
              + marginLeverageText(effectiveLeverage);
    } else {
      financingText = label("sxb.ui.ticket.financing.cash", "CASH");
    }
    if (marginEligible && ticketFinancing == TicketFinancing.MARGIN_LONG) {
      int leverageMinimum = MarginLeverageV1.MIN_HALF_UNITS;
      int leverageMaximum = tradingSettings.maximumMarginLeverageHalfUnits();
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
                      () -> buttonPressed(OPTION_TICKET_MARGIN_TOGGLE)),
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
                      marginEligible || ticketFinancing == TicketFinancing.MARGIN_LONG,
                      false,
                      TradingFormContentV1.ToneV1.MUTED,
                      () -> buttonPressed(OPTION_TICKET_MARGIN_TOGGLE)),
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
                    label("sxb.ui.ticket.order_type", "TYPE"),
                    0.8f,
                    36,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-mode-market",
                    label("sxb.ui.ticket.market", "Market"),
                    true,
                    ticketMode == TicketMode.MARKET,
                    ticketMode == TicketMode.MARKET
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(OPTION_TICKET_MODE_MARKET)),
                1f),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-mode-limit",
                    label("sxb.ui.ticket.limit", "Limit"),
                    true,
                    ticketMode == TicketMode.LIMIT,
                    ticketMode == TicketMode.LIMIT
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(OPTION_TICKET_MODE_LIMIT)),
                1f)));
    String quantityBeforeEdit = orderQuantityDraft;
    blocks.add(
        TradingFormContentV1.row(
            compactButtonHeight,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    label("sxb.ui.orders.quantity", "QTY"),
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
                        () -> buttonPressed(OPTION_TICKET_QUANTITY_MINUS)),
                    1f,
                    TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH)
                .withFixedWidth(TradingWorkstationMetricsV1.STEP_BUTTON_WIDTH),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "ticket-quantity-input",
                    orderQuantityDraft,
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    true,
                    new TradingFormContentV1.TextInputListenerV1() {
                      @Override
                      public void changed(String value) {
                        orderQuantityDraft = value == null ? "" : value;
                      }

                      @Override
                      public void submitted(String value) {
                        commitInlineQuantity(value, quantityBeforeEdit);
                      }

                      @Override
                      public void cancelled() {
                        cancelInlineDraft(() -> orderQuantityDraft = quantityBeforeEdit);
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
                        () -> buttonPressed(OPTION_TICKET_QUANTITY_PLUS)),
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
                    label("sxb.ui.ticket.max", "MAX"),
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(OPTION_TICKET_FILL_QUANTITY)),
                1f,
                120)));
    if (ticketMode != TicketMode.MARKET) {
      if (orderPriceDraft == null || orderPriceDraft.isEmpty()) {
        orderPriceDraft = priceText(defaultConditionalPrice(market));
      }
      String priceBeforeEdit = orderPriceDraft;
      blocks.add(
          TradingFormContentV1.row(
              compactButtonHeight,
              4,
              TradingFormContentV1.textCell(
                      TradingFormContentV1.TextRoleV1.CAPTION,
                      TradingFormContentV1.ToneV1.MUTED,
                      ticketMode == TicketMode.LIMIT
                          ? label("sxb.ui.workstation.limit_price", "LIMIT")
                          : label("sxb.ui.workstation.trigger_price", "TRIGGER"),
                      0.9f,
                      48,
                      UiTextAlignment.LEFT)
                  .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
              TradingFormContentV1.textFieldCell(
                  new TradingFormContentV1.TextInputSpecV1(
                      "ticket-price-input",
                      orderPriceDraft,
                      "0.00",
                      TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                      true,
                      new TradingFormContentV1.TextInputListenerV1() {
                        @Override
                        public void changed(String value) {
                          orderPriceDraft = value == null ? "" : value;
                        }

                        @Override
                        public void submitted(String value) {
                          commitInlinePrice(value, priceBeforeEdit);
                        }

                        @Override
                        public void cancelled() {
                          cancelInlineDraft(() -> orderPriceDraft = priceBeforeEdit);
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
                          () -> buttonPressed(OPTION_TICKET_PRICE_MINUS)),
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
                          () -> buttonPressed(OPTION_TICKET_PRICE_PLUS)),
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
                      label("sxb.ui.ticket.last", "LAST"),
                      true,
                      false,
                      TradingFormContentV1.ToneV1.INFO,
                      () -> buttonPressed(OPTION_TICKET_PRICE_LAST)),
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
                    label("sxb.ui.ticket.execution", "执行"),
                    0.72f,
                    36,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-execution-auto",
                    label("sxb.ui.ticket.auto_batch_short", "智能执行"),
                    ticketMode != TicketMode.STOP,
                    ticketAutoBatch,
                    ticketAutoBatch
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(OPTION_TICKET_AUTO_BATCH)),
                1f,
                42),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-execution-day",
                    label("sxb.ui.ticket.tif.day", "DAY"),
                    true,
                    !ticketAutoBatch && orderTimeInForce == TimeInForce.DAY,
                    !ticketAutoBatch && orderTimeInForce == TimeInForce.DAY
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(OPTION_TICKET_TIF_DAY)),
                1f,
                38),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-execution-gtc",
                    label("sxb.ui.ticket.tif.gtc", "GTC"),
                    true,
                    !ticketAutoBatch && orderTimeInForce == TimeInForce.GTC,
                    !ticketAutoBatch && orderTimeInForce == TimeInForce.GTC
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(OPTION_TICKET_TIF_GTC)),
                1f,
                38)));
    blocks.add(
        TradingFormContentV1.row(
            20,
            4,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                marginEligible && ticketFinancing == TicketFinancing.MARGIN_LONG
                    ? label("sxb.ui.runtime.available_margin", "可用保证金")
                        + " "
                        + ticketAvailableMarginText(current)
                    : label("sxb.ui.runtime.cash_free", "可用现金")
                        + " "
                        + ticketSpendableCashText(current),
                1f,
                80,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.INFO,
                label("sxb.ui.workstation.estimated_value", "预计成交额")
                    + " "
                    + estimatedTicketValue(market),
                1f,
                80,
                UiTextAlignment.LEFT)));
    String secondarySummary;
    if (marginEligible && ticketFinancing == TicketFinancing.MARGIN_LONG) {
      secondarySummary =
          label("sxb.ui.ticket.initial_margin", "保证金")
              + " "
              + (ticketMarginPreview == null
                  ? "-"
                  : money(ticketMarginPreview.estimatedInitialMargin().minorUnits()))
              + "   "
              + label("sxb.ui.ticket.liquidation", "强平")
              + " "
              + (ticketMarginPreview == null
                  ? "-"
                  : ticketMarginPreview
                      .estimatedLiquidationPrice()
                      .map(TradingTerminalDialogPlugin::priceText)
                      .orElse("-"));
    } else {
      secondarySummary =
          label("sxb.ui.ticket.financing", "融资")
              + " "
              + (ticketFinancing == TicketFinancing.CASH
                  ? label("sxb.ui.ticket.financing.cash", "现金")
                  : ticketFinancing == TicketFinancing.SHORT_OPEN
                      ? label("sxb.ui.ticket.open_short", "开空")
                      : label("sxb.ui.ticket.cover_short", "回补"));
    }
    if (!activeBatches.isEmpty()) {
      long remaining = 0L;
      for (OrderV2 order : activeBatches) {
        remaining = saturatedAdd(remaining, order.remainingQuantity().units());
      }
      secondarySummary =
          String.format(
              Locale.ROOT,
              label("sxb.ui.ticket.auto_batch_active", "智能委托 %d 笔 · 剩余 %s 股 · 冻结 %s；先撤销再加单"),
              activeBatches.size(),
              Long.toString(remaining),
              money(current.account().orderReserved().minorUnits()));
    } else if (insufficientCashForTicket) {
      long spendableCash = ticketSpendableCashMinorUnits(current);
      long shortfall;
      try {
        shortfall = Math.subtractExact(cashReservation.get().total().minorUnits(), spendableCash);
      } catch (ArithmeticException overflow) {
        shortfall = Long.MAX_VALUE;
      }
      secondarySummary =
          String.format(
              Locale.ROOT,
              label("sxb.ui.ticket.cash_before_submit", "预计预占 %s · 可用 %s · 不足 %s"),
              money(cashReservation.get().total().minorUnits()),
              money(spendableCash),
              money(shortfall));
    } else if (ticketAutoBatch && ticketMode != TicketMode.STOP) {
      secondarySummary =
          label("sxb.ui.ticket.auto_batch_summary", "整笔目标交给系统逐日执行；每日最多使用真实流动性百分之十，余额跨日保留");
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
      actionText = ticketSubmitText(true);
    } else if (insufficientCashForTicket) {
      actionText = label("sxb.ui.ticket.insufficient_cash_short", "可用现金不足");
    } else {
      actionText = ticketSubmitText(false);
    }
    blocks.add(
        TradingFormContentV1.row(
            actionHeight,
            0,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-submit",
                    actionText,
                    activeBatches.isEmpty() && !insufficientCashForTicket && !isRuntimeViewStale(),
                    true,
                    ticketSide == TicketSide.BUY
                        ? TradingFormContentV1.ToneV1.POSITIVE
                        : TradingFormContentV1.ToneV1.NEGATIVE,
                    () -> buttonPressed(OPTION_TICKET_PREVIEW)),
                1f)));

    if (ticketSide == TicketSide.SELL && ticketFinancing != TicketFinancing.SHORT_OPEN) {
      String sellAllOption =
          ticketMode == TicketMode.MARKET
              ? OPTION_SELL_ALL_MARKET
              : ticketMode == TicketMode.LIMIT ? OPTION_SELL_ALL_LIMIT : OPTION_STOP_ALL;
      blocks.add(
          TradingFormContentV1.row(
              28,
              0,
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "ticket-sell-all",
                      label("sxb.ui.ticket.sell_all", "Close entire position"),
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
            ticketPositionLine(current, instrumentId)));
    blocks.add(tradingSignalBalanceBlock(market));
    List<TradingFormContentV1.BlockV1> groupedBlocks =
        new ArrayList<TradingFormContentV1.BlockV1>();
    groupedBlocks.add(
        TradingFormContentV1.group(
            "ticket-quote", TradingFormContentV1.ToneV1.ACCENT, blocks.subList(0, quoteEnd)));
    groupedBlocks.add(
        TradingFormContentV1.group(
            "ticket-direction",
            ticketSide == TicketSide.BUY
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
        new TradingTicketViewV1.Content(
            new TradingFormContentV1(groupedBlocks), card, positionCardHeight));
  }

  /**
   * 权威读取失败时保留最后一份已提交画面的只读检查器。
   *
   * <p>该方法只读取 display snapshot，不构造命令、不请求 margin preview，也不注册任何按钮； 交易恢复仍必须等待新的 runtime snapshot。
   */
  /** 右侧底部的位置卡只显示同一 committed 快照中的仓位、风险与可执行动作。 */
  private TradingFormContentV1 positionCardContent(
      CommittedSnapshotV1 snapshot,
      FillStagedCommitMarketStateV1 market,
      String instrumentId,
      int height,
      int cardWidth,
      PositionAggregate position) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.INFO,
            label("sxb.ui.position.card", "POSITION").toUpperCase(Locale.ROOT)));
    List<OrderV2> activeBatches = activeAutoBatchOrders(snapshot, instrumentId);
    if (!activeBatches.isEmpty() && height >= 190f) {
      long requested = 0L;
      long remaining = 0L;
      for (OrderV2 order : activeBatches) {
        requested = saturatedAdd(requested, order.requestedQuantity().units());
        remaining = saturatedAdd(remaining, order.remainingQuantity().units());
      }
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              activeBatches.size() > 1
                  ? TradingFormContentV1.ToneV1.NEGATIVE
                  : TradingFormContentV1.ToneV1.ACCENT,
              label("sxb.ui.position.auto_batch_progress", "智能委托")
                  + " "
                  + activeBatches.size()
                  + "  "
                  + Math.max(0L, requested - remaining)
                  + "/"
                  + requested
                  + " · "
                  + label("sxb.ui.position.auto_batch_remaining", "剩余")
                  + " "
                  + remaining));
    }
    boolean hasPosition =
        position != null
            && !position.overflow
            && position.units != 0L
            && position.units != Long.MIN_VALUE
            && position.costMinor != Long.MIN_VALUE;
    boolean longPosition = hasPosition && position.units > 0L;
    StockRiskPositionValuationV1 riskPosition = null;
    Optional<StockRiskSnapshotV1> riskSnapshot =
        snapshot.riskResult().flatMap(result -> result.snapshot());
    if (riskSnapshot.isPresent()) {
      for (StockRiskPositionValuationV1 value : riskSnapshot.get().positions()) {
        if (instrumentId.equals(value.instrumentId())) {
          riskPosition = value;
          break;
        }
      }
    }
    if (!hasPosition) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              label("sxb.ui.position.none", "No open position for this company.")));
    } else {
      long units = Math.abs(position.units);
      long mark = market.snapshot().cleanMark().raw();
      long pnl;
      try {
        long value = Math.multiplyExact(mark, units);
        pnl =
            longPosition
                ? Math.subtractExact(value, position.costMinor)
                : Math.subtractExact(Math.negateExact(position.costMinor), value);
      } catch (ArithmeticException overflow) {
        pnl = Long.MIN_VALUE;
      }
      long margin =
          riskPosition == null ? Long.MIN_VALUE : riskPosition.initialMargin().minorUnits();
      long roiPpm = Long.MIN_VALUE;
      if (pnl != Long.MIN_VALUE && margin > 0L) {
        try {
          roiPpm =
              java.math.BigInteger.valueOf(pnl)
                  .multiply(java.math.BigInteger.valueOf(1_000_000L))
                  .divide(java.math.BigInteger.valueOf(margin))
                  .longValueExact();
        } catch (ArithmeticException ignored) {
          roiPpm = Long.MIN_VALUE;
        }
      }
      String side =
          longPosition
              ? label("sxb.ui.position.long", "LONG")
              : label("sxb.ui.position.short", "SHORT");
      Color sideColor = longPosition ? WORKSTATION_BUY : WORKSTATION_SELL;
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              formToneForColor(sideColor),
              side
                  + "  "
                  + label("sxb.ui.position.units", "QTY")
                  + " "
                  + units
                  + "   "
                  + label("sxb.ui.position.pnl", "PNL")
                  + " "
                  + (pnl == Long.MIN_VALUE ? "-" : signedMoney(pnl))));
      String roiText =
          roiPpm == Long.MIN_VALUE ? "-" : String.format(Locale.ROOT, "%+.2f%%", roiPpm / 10_000d);
      TradingFormContentV1.ToneV1 roiTone =
          roiPpm == Long.MIN_VALUE || roiPpm == 0L
              ? TradingFormContentV1.ToneV1.MUTED
              : roiPpm > 0L
                  ? TradingFormContentV1.ToneV1.POSITIVE
                  : TradingFormContentV1.ToneV1.NEGATIVE;
      blocks.add(
          TradingFormContentV1.inlineText(
              "position-return",
              TradingFormContentV1.TextRoleV1.CAPTION,
              UiTextAlignment.LEFT,
              TradingFormContentV1.span(
                  label("sxb.ui.position.return", "ROE") + " ", TradingFormContentV1.ToneV1.MUTED),
              TradingFormContentV1.span(roiText, roiTone)));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              label("sxb.ui.position.margin", "MARGIN")
                  + " "
                  + (margin == Long.MIN_VALUE ? "-" : money(margin))
                  + (cardWidth >= 260
                      ? "   "
                          + label("sxb.ui.position.leverage", "LEV")
                          + " "
                          + (riskPosition == null || margin <= 0L
                              ? "-"
                              : java.math.BigDecimal.valueOf(
                                          riskPosition.riskNotional().minorUnits())
                                      .divide(
                                          java.math.BigDecimal.valueOf(margin),
                                          2,
                                          RoundingMode.HALF_UP)
                                      .toPlainString()
                                  + "x")
                      : "")
                  + "   "
                  + label("sxb.ui.position.margin_ratio", "RATIO")
                  + " "
                  + riskSnapshot
                      .flatMap(
                          value ->
                              value.marginRatioPpm().isPresent()
                                  ? Optional.of(
                                      String.format(
                                          Locale.ROOT,
                                          "%.2f%%",
                                          value.marginRatioPpm().getAsLong() / 10_000d))
                                  : Optional.<String>empty())
                      .orElse("-")));
      BigDecimal average =
          BigDecimal.valueOf(Math.abs(position.costMinor))
              .divide(BigDecimal.valueOf(units), Money.DECIMAL_SCALE, RoundingMode.HALF_UP)
              .movePointLeft(4);
      Optional<Price> liquidation =
          riskSnapshot.flatMap(value -> LIQUIDATION_PRICE_ESTIMATOR.estimate(value, instrumentId));
      String liquidationText = "-";
      if (riskSnapshot.isPresent() && riskPosition != null) {
        liquidationText =
            liquidation
                .map(TradingTerminalDialogPlugin::priceText)
                .orElse(
                    riskSnapshot.get().requiresLiquidation()
                        ? label("sxb.ui.position.liquidation_triggered", "Triggered")
                        : label("sxb.ui.position.liquidation_none", "None"));
      }
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              label("sxb.ui.position.entry", "ENTRY")
                  + " "
                  + average.stripTrailingZeros().toPlainString()
                  + "   "
                  + label("sxb.ui.position.mark", "MARK")
                  + " "
                  + priceText(market.snapshot().cleanMark())
                  + "   "
                  + label("sxb.ui.position.liquidation", "LIQ")
                  + " "
                  + liquidationText));
      if (height >= 200f) {
        long entryRaw = Math.abs(position.costMinor) / units;
        appendPositionExitPriceBlocks(blocks, snapshot, instrumentId, entryRaw);
      }
    }

    blocks.add(
        TradingFormContentV1.text(
            "position-close-percentage",
            TradingFormContentV1.TextRoleV1.CAPTION,
            hasPosition ? TradingFormContentV1.ToneV1.INFO : TradingFormContentV1.ToneV1.MUTED,
            positionClosePercentageText(),
            UiTextAlignment.LEFT));
    blocks.add(
        TradingFormContentV1.text(
            "position-close-quantity",
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            positionCloseQuantityText(),
            UiTextAlignment.LEFT));
    blocks.add(
        TradingFormContentV1.row(
            26,
            0,
            TradingFormContentV1.sliderCell(
                new TradingFormContentV1.SliderSpecV1(
                    "position-close-slider",
                    POSITION_CLOSE_MIN_PERCENT,
                    POSITION_CLOSE_MAX_PERCENT,
                    1,
                    positionClosePercentageDraft,
                    TradingSliderV1.evenMarkers(
                        POSITION_CLOSE_MIN_PERCENT, POSITION_CLOSE_MAX_PERCENT, 4),
                    TradingFormContentV1.ToneV1.INFO,
                    hasPosition,
                    (value, committed) -> {
                      positionClosePercentageDraft = value;
                      updatePositionCloseCardLabels();
                      if (committed) {
                        preparePositionCloseDraft(value);
                      }
                    }),
                1f,
                80)));
    String leftActionOption =
        activeBatches.isEmpty() ? OPTION_POSITION_EXIT_PLAN : OPTION_TICKET_CANCEL_AUTO_BATCH;
    blocks.add(
        TradingFormContentV1.row(
            28,
            4,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "position-card-left-action",
                    activeBatches.isEmpty()
                        ? label("sxb.ui.position.exit_plan", "止盈/止损")
                        : label("sxb.ui.position.cancel_auto_batch", "撤销智能单"),
                    !activeBatches.isEmpty() || longPosition,
                    false,
                    !activeBatches.isEmpty()
                        ? TradingFormContentV1.ToneV1.NEGATIVE
                        : longPosition
                            ? TradingFormContentV1.ToneV1.WARNING
                            : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(leftActionOption)),
                1f,
                72),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "position-card-close",
                    label("sxb.ui.position.close", "CLOSE"),
                    hasPosition,
                    false,
                    TradingFormContentV1.ToneV1.ACCENT,
                    () -> buttonPressed(OPTION_POSITION_CLOSE)),
                1f,
                72)));
    return new TradingFormContentV1(blocks);
  }

  private static List<OrderV2> activeAutoBatchOrders(
      CommittedSnapshotV1 snapshot, String instrumentId) {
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

  private void appendPositionExitPriceBlocks(
      List<TradingFormContentV1.BlockV1> blocks,
      CommittedSnapshotV1 snapshot,
      String instrumentId,
      long entryRaw) {
    Optional<Price> takeProfit = Optional.empty();
    Optional<Price> stopLoss = Optional.empty();
    Optional<Price> trailing = Optional.empty();
    for (OrderReadViewV1 view : snapshot.activeOrders()) {
      OrderV2 order = view.order();
      if (!order.instrumentId().equals(instrumentId)
          || order.orderType() != OrderType.BASIC_STOP
          || !order.triggerPrice().isPresent()) {
        continue;
      }
      String key = order.idempotencyKey().toLowerCase(Locale.ROOT);
      if (key.contains("take_profit")) {
        takeProfit = order.triggerPrice();
      } else if (key.contains("trailing_stop")) {
        trailing = order.triggerPrice();
      } else if (key.contains("stop_loss") || !stopLoss.isPresent()) {
        stopLoss = order.triggerPrice();
      }
    }
    if (!takeProfit.isPresent() && !stopLoss.isPresent() && !trailing.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              label("sxb.ui.position.exit_prices_empty", "止盈 -- / 止损 --")));
      return;
    }
    if (takeProfit.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              formToneForColor(directionColor(takeProfit.get().raw() - entryRaw)),
              exitPlanPriceSummary(
                  label("sxb.ui.exit_plan.mode.take_profit", "固定止盈"), takeProfit.get(), entryRaw)));
    }
    if (stopLoss.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              formToneForColor(directionColor(stopLoss.get().raw() - entryRaw)),
              exitPlanPriceSummary(
                  label("sxb.ui.exit_plan.mode.stop_loss", "固定止损"), stopLoss.get(), entryRaw)));
    }
    if (trailing.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              formToneForColor(directionColor(trailing.get().raw() - entryRaw)),
              exitPlanPriceSummary(
                  label("sxb.ui.exit_plan.mode.trailing", "移动止损"), trailing.get(), entryRaw)));
    }
  }

  private static TradingFormContentV1.ToneV1 formToneForColor(Color color) {
    if (WORKSTATION_BUY.equals(color)) {
      return TradingFormContentV1.ToneV1.POSITIVE;
    }
    if (WORKSTATION_SELL.equals(color)) {
      return TradingFormContentV1.ToneV1.NEGATIVE;
    }
    if (WORKSTATION_INFO.equals(color)) {
      return TradingFormContentV1.ToneV1.INFO;
    }
    if (WORKSTATION_WARM.equals(color) || WORKSTATION_ACCENT.equals(color)) {
      return TradingFormContentV1.ToneV1.WARNING;
    }
    if (WORKSTATION_MUTED.equals(color) || WORKSTATION_GRID.equals(color)) {
      return TradingFormContentV1.ToneV1.MUTED;
    }
    return TradingFormContentV1.ToneV1.TEXT;
  }

  private String exitPlanPriceSummary(String mode, Price trigger, long entryRaw) {
    java.math.BigDecimal leverage = selectedEffectiveLeverage();
    java.math.BigDecimal marginReturnPercent =
        java.math.BigDecimal.valueOf(trigger.raw() - entryRaw)
            .divide(java.math.BigDecimal.valueOf(Math.max(1L, entryRaw)), 8, RoundingMode.HALF_UP)
            .multiply(leverage)
            .movePointRight(2);
    return mode
        + " "
        + priceText(trigger)
        + " "
        + String.format(Locale.ROOT, "(%+.2f%%)", marginReturnPercent.doubleValue());
  }

  private void buildAccountActionTicket(float width, float height, CommittedSnapshotV1 current) {
    buildTradingPanelView(width, height, accountActionTicketContent(current), 10, 6);
  }

  private TradingFormContentV1 accountActionTicketContent(CommittedSnapshotV1 current) {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            label("sxb.ui.nav.account", "ACCOUNT").toUpperCase(Locale.ROOT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.VALUE,
            TradingFormContentV1.ToneV1.ACCENT,
            money(current.account().cash().minorUnits())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + money(current.account().cashFree().minorUnits())
                + "   "
                + label("sxb.ui.runtime.reserved", "Reserved")
                + " "
                + money(current.account().orderReserved().minorUnits())
                + "\n"
                + label("sxb.ui.runtime.available_to_withdraw", "Available to withdraw")
                + " "
                + money(current.availableToWithdrawMinorUnits())));
    blocks.add(TradingFormContentV1.divider());
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            label("sxb.ui.ticket.cash_transfer", "CASH TRANSFER").toUpperCase(Locale.ROOT)));
    WalletRecoverySnapshotV1 recoverySnapshot = walletRecoverySnapshot();
    boolean normalWalletOperations = recoverySnapshot.normalWalletOperationsAllowed();
    String depositBeforeEdit = walletDepositDraft;
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                label("sxb.ui.wallet.custom_deposit", "Custom deposit"),
                0.85f,
                70,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "wallet-deposit-input",
                    walletDepositDraft,
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    normalWalletOperations,
                    new TradingFormContentV1.TextInputListenerV1() {
                      @Override
                      public void changed(String value) {
                        walletDepositDraft = value == null ? "" : value;
                      }

                      @Override
                      public void submitted(String value) {
                        walletDepositDraft = value == null ? "" : value.trim();
                      }

                      @Override
                      public void cancelled() {
                        walletDepositDraft = depositBeforeEdit;
                        renderLocal();
                      }
                    },
                    StarsectorUiClipboardV1.INSTANCE),
                2.1f,
                72),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-deposit-submit",
                    label("sxb.ui.wallet.mode.deposit", "Deposit"),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    () -> buttonPressed(OPTION_INLINE_DEPOSIT)),
                1f,
                56)));
    String withdrawBeforeEdit = walletWithdrawalDraft;
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                label("sxb.ui.wallet.custom_withdraw", "Custom withdrawal"),
                0.85f,
                70,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "wallet-withdraw-input",
                    walletWithdrawalDraft,
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    normalWalletOperations,
                    new TradingFormContentV1.TextInputListenerV1() {
                      @Override
                      public void changed(String value) {
                        walletWithdrawalDraft = value == null ? "" : value;
                      }

                      @Override
                      public void submitted(String value) {
                        walletWithdrawalDraft = value == null ? "" : value.trim();
                      }

                      @Override
                      public void cancelled() {
                        walletWithdrawalDraft = withdrawBeforeEdit;
                        renderLocal();
                      }
                    },
                    StarsectorUiClipboardV1.INSTANCE),
                2.1f,
                72),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-withdraw-submit",
                    label("sxb.ui.wallet.mode.withdraw", "Withdraw"),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.INFO,
                    () -> buttonPressed(OPTION_INLINE_WITHDRAW)),
                1f,
                56)));
    blocks.add(
        TradingFormContentV1.row(
            30,
            5,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-deposit-preset",
                    String.format(
                        Locale.ROOT,
                        label("sxb.ui.wallet.deposit_1000", "Deposit %s"),
                        money(
                            Money.ofCredits(tradingSettings.walletDepositCredits()).minorUnits())),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    () -> buttonPressed(OPTION_DEPOSIT_ONE_THOUSAND)),
                1f,
                72),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-withdraw-preset",
                    String.format(
                        Locale.ROOT,
                        label("sxb.ui.wallet.withdraw_1000", "Withdraw %s"),
                        money(
                            Money.ofCredits(tradingSettings.walletWithdrawalCredits())
                                .minorUnits())),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.TEXT,
                    () -> buttonPressed(OPTION_WITHDRAW_ONE_THOUSAND)),
                1f,
                72)));
    blocks.add(TradingFormContentV1.divider());
    if (!recoverySnapshot.available()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.WARNING,
              label("sxb.ui.wallet.recovery_section", "WALLET RECOVERY")
                  + ": "
                  + label("sxb.ui.wallet.recovery_unavailable", "evidence unavailable")
                  + "\n"
                  + label(
                      "sxb.ui.wallet.recovery_reload_hint",
                      "Save and fully reload the campaign before trying again.")));
    } else if (recoverySnapshot.statuses().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.INFO,
              label("sxb.ui.runtime.position_value", "Position value")
                  + " "
                  + money(current.positionValueMinorUnits())
                  + "   "
                  + label("sxb.ui.runtime.active_orders", "Active orders")
                  + " "
                  + current.activeOrders().size()));
    } else {
      WalletRecoveryStatusV1 recovery = recoverySnapshot.statuses().get(0);
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.WARNING,
              label("sxb.ui.wallet.recovery_section", "WALLET RECOVERY")
                  + ": "
                  + walletModeText(recovery.mode())
                  + " "
                  + money(recovery.requestedAmount().minorUnits())
                  + "\n"
                  + (recovery.kind() == WalletShortTransactionStatusKindV1.HOST_EFFECT_PENDING
                      ? label("sxb.ui.wallet.state.prepared", "Wallet effect pending")
                      : label("sxb.ui.wallet.state.recovery_required", "Recovery required"))
                  + (recovery.compensationApplied()
                      ? " / "
                          + label(
                              "sxb.ui.wallet.recovery.compensated",
                              "Reverse compensation confirmed; save and reload")
                      : "")));
    }
    return new TradingFormContentV1(blocks);
  }

  private LabelAPI addWorkstationTextAt(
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
  private LabelAPI addWorkstationPassiveTextAt(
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
  private static LabelAPI addFittedPara(
      TooltipMakerAPI tooltip, String text, Color color, float spacing) {
    float width =
        tooltip.getPosition() != null && tooltip.getPosition().getWidth() > 0f
            ? tooltip.getPosition().getWidth()
            : Math.max(80f, tooltip.getWidthSoFar());
    return addFittedPara(tooltip, text, color, spacing, width);
  }

  private static LabelAPI addFittedPara(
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

  private static String fitWorkstationTextLines(
      TooltipMakerAPI tooltip, String text, float availableWidth) {
    return fitWorkstationTextLines(tooltip, text, availableWidth, Integer.MAX_VALUE);
  }

  private static String fitWorkstationTextLines(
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

  private static int fittingPrefixLength(
      TooltipMakerAPI tooltip, String text, float availableWidth) {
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

  private static int preferredWrapIndex(String text, int fitting) {
    int minimum = Math.max(1, fitting / 2);
    for (int index = fitting; index >= minimum; index--) {
      char value = text.charAt(index - 1);
      if (Character.isWhitespace(value) || "，。；、,.;/：:".indexOf(value) >= 0) {
        return index;
      }
    }
    return fitting;
  }

  private static String ellipsizeToWidth(
      TooltipMakerAPI tooltip, String text, float availableWidth) {
    String shortened = tooltip.shortenString(text, availableWidth);
    return shortened == null ? "" : shortened;
  }

  private ButtonAPI addWorkstationButtonAt(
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
            || textColor.equals(WORKSTATION_BUY)
            || textColor.equals(WORKSTATION_SELL));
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
  private ButtonAPI addWorkstationListRowButtonAt(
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

  private String positionClosePercentageText() {
    return label("sxb.ui.position.close_percentage", "平仓比例")
        + " "
        + positionClosePercentageDraft
        + "%";
  }

  private String positionCloseQuantityText() {
    long quantity = positionCloseQuantityAt(positionClosePercentageDraft);
    return label("sxb.ui.position.close_quantity", "可平")
        + " "
        + (quantity <= 0L ? "-" : Long.toString(quantity))
        + " "
        + label("sxb.ui.position.shares", "股");
  }

  private long positionCloseQuantityAt(int percentage) {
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

  private void setTicketMarginLeverageFromSlider(int halfUnits, boolean commit) {
    MarginLeverageV1 next =
        MarginLeverageV1.clampToMaximum(
            halfUnits, tradingSettings.maximumMarginLeverageHalfUnits());
    MarginLeverageV1 effectiveLeverage = effectiveTicketMarginLeverage();
    if (next.equals(effectiveLeverage)) {
      ticketMarginLeverage = effectiveLeverage;
      if (commit) {
        renderLocal();
      }
      return;
    }
    ticketMarginLeverage = next;
    if (activeTradingTicketView != null
        && activeTradingTicketView.form().hasAction("ticket-financing")) {
      activeTradingTicketView
          .form()
          .action("ticket-financing")
          .setLabel(
              label("sxb.ui.ticket.financing.margin", "MARGIN") + " " + marginLeverageText(next));
    }
    if (commit) {
      renderLocal();
    }
  }

  private static String marginLeverageText(MarginLeverageV1 leverage) {
    return leverage.toString();
  }

  private MarginLeverageV1 effectiveTicketMarginLeverage() {
    return MarginLeverageV1.clampToMaximum(
        ticketMarginLeverage.halfUnits(), tradingSettings.maximumMarginLeverageHalfUnits());
  }

  private float buttonWidthForText(String text, float minimumWidth) {
    WorkstationRegion region = activeWorkstationRegion;
    if (region == null) {
      return Math.max(24f, minimumWidth);
    }
    TooltipMakerAPI measure = region.panel.createUIElement(1f, 1f, false);
    measure.setParaFontDefault();
    return Math.max(minimumWidth, Math.min(480f, measure.computeStringWidth(text) + 12f));
  }

  private float addRightAlignedChartControl(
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

  private String signedPercent(long ppm) {
    return String.format(Locale.ROOT, "%+.2f%%", ppm / 10_000d);
  }

  private String marketReturnText(ViewV1 summary) {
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

  /** 创建标的详情的稳定单行结构，后续只更新标签文字。 */
  private void buildStableQuotePanel(
      TooltipMakerAPI ui, CommittedSnapshotV1 snapshot, float width) {
    ui.setParaFontDefault();
    LabelAPI title = addFittedPara(ui, " ", WORKSTATION_ACCENT, 1f);
    LabelAPI quote = addFittedPara(ui, " ", WORKSTATION_INFO, 0f);
    quotePanelState = new QuotePanelState(ui, title, null, null, quote, null, null, null);
    updateStableQuotePanel(ui, snapshot, width);
  }

  /** 原地更新标的详情；所有行按 Tooltip 的真实字体宽度截断，避免自动换行叠字。 */
  private void updateStableQuotePanel(
      TooltipMakerAPI ui, CommittedSnapshotV1 snapshot, float width) {
    QuotePanelState state = quotePanelState;
    if (state == null) {
      return;
    }
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(snapshot);
    if (!selected.isPresent()) {
      setStableQuoteText(ui, state.title, "-", width);
      setStableQuoteText(
          ui, state.quote, label("sxb.ui.order.no_market", "No committed market."), width);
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
                + priceDeltaText(delta)
                + "  "
                + priceChangePercent(previous.get(), market.snapshot().cleanMark());
      } catch (ArithmeticException ignored) {
        changeText = "-";
      }
    }
    setStableQuoteText(ui, state.title, priceText(market.snapshot().cleanMark()), width);
    setStableQuoteText(ui, state.name, instrumentBusinessTitle(instrumentId), width);
    setStableQuoteText(
        ui, state.change, label("sxb.ui.runtime.change", "CHANGE") + "  " + changeText, width);
    setStableQuoteText(
        ui,
        state.quote,
        label("sxb.ui.runtime.bid", "BID")
            + " "
            + priceText(market.snapshot().bid())
            + "  "
            + label("sxb.ui.runtime.ask", "ASK")
            + " "
            + priceText(market.snapshot().ask())
            + "  "
            + label("sxb.ui.runtime.spread", "SPREAD")
            + " "
            + rawPriceText(
                Math.subtractExact(market.snapshot().ask().raw(), market.snapshot().bid().raw()))
            + "  "
            + label("sxb.ui.orders.fill_tick", "TICK")
            + " "
            + market.snapshot().tick()
            + "  "
            + instrumentStatusWithReason(market),
        width);

    String range = "-";
    long high = Long.MIN_VALUE;
    long low = Long.MAX_VALUE;
    for (CommittedPriceSampleV1 sample : readPriceHistoryDirect(instrumentId)) {
      if (sample.dayId() != market.snapshot().dayId()) {
        continue;
      }
      high = Math.max(high, sample.price().raw());
      low = Math.min(low, sample.price().raw());
    }
    if (high != Long.MIN_VALUE) {
      range = priceText(Price.ofRaw(low)) + " - " + priceText(Price.ofRaw(high));
    }
    setStableQuoteText(
        ui,
        state.session,
        label("sxb.ui.workstation.session_range", "SESSION RANGE")
            + " "
            + range
            + "  "
            + label("sxb.ui.runtime.cash_balance", "Cash balance")
            + " "
            + money(snapshot.account().cashFree().minorUnits()),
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
          label("sxb.ui.runtime.positions", "POSITION")
              + " "
              + units
              + "  "
              + label("sxb.ui.workstation.average_cost", "AVG COST")
              + " "
              + average.stripTrailingZeros().toPlainString(),
          width);
    } else {
      setStableQuoteText(
          ui, state.position, label("sxb.ui.runtime.positions", "POSITION") + " 0", width);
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
          label("sxb.ui.runtime.risk", "RISK")
              + " "
              + riskStatusText(riskSnapshot.status())
              + "  "
              + label("sxb.ui.runtime.margin_ratio", "MARGIN")
              + " "
              + ratio;
    }
    setStableQuoteText(ui, state.risk, riskText, width);

    String compactTitle =
        priceText(market.snapshot().cleanMark())
            + "   "
            + instrumentBusinessTitle(instrumentId)
            + "   "
            + changeText;
    StringBuilder compactDetail =
        new StringBuilder(label("sxb.ui.runtime.bid", "BID"))
            .append(' ')
            .append(priceText(market.snapshot().bid()))
            .append("   ")
            .append(label("sxb.ui.runtime.ask", "ASK"))
            .append(' ')
            .append(priceText(market.snapshot().ask()));
    if (!"-".equals(range)) {
      compactDetail
          .append("   ")
          .append(label("sxb.ui.workstation.session_range", "SESSION RANGE"))
          .append(' ')
          .append(range);
    }
    compactDetail
        .append("   ")
        .append(label("sxb.ui.runtime.positions", "POSITION"))
        .append(' ')
        .append(units < 0L ? "-" : Long.toString(units));
    if (!riskText.isEmpty()) {
      compactDetail.append("   ").append(riskText);
    }
    setStableQuoteText(ui, state.title, compactTitle, width);
    setStableQuoteText(ui, state.quote, compactDetail.toString(), width);
  }

  private static void setStableQuoteText(
      TooltipMakerAPI ui, LabelAPI label, String text, float width) {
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

  private Optional<RiskAccountProjectionReadViewV1> riskAccountProjection(
      CommittedSnapshotV1 snapshot) {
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

  private void clearRiskAccountProjectionCache() {
    riskProjectionCache = null;
    riskProjectionSnapshot = null;
    riskProjectionRuntime = null;
    riskProjectionInstrumentId = null;
  }

  private String riskEventLine(RiskEventTimelineViewV1.EventV1 event) {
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

  private String riskEventKindText(RiskEventTimelineViewV1.EventKindV1 kind) {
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

  private String riskEventSeverityText(RiskEventTimelineViewV1.SeverityV1 severity) {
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

  private static Color riskStateColor(CommittedSnapshotV1 snapshot) {
    if (!snapshot.riskResult().isPresent() || !snapshot.riskResult().get().snapshot().isPresent()) {
      return WORKSTATION_ACCENT;
    }
    return riskColor(snapshot.riskResult().get().snapshot().get().status());
  }

  /** 将同一工具的多批持仓压成一行玩家可读摘要。 */
  private static Map<String, PositionAggregate> aggregatePositions(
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

  /** 把 NPC 分红公告、权益与两阶段支付动作映射为共享面板块和稳定动作。 */
  private void appendDividendSideBlocks(List<TradingFormContentV1.BlockV1> blocks) {
    if (!dividendUiProvider.isPresent()) {
      return;
    }
    if (!dividendProjection.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              dividendReadError == null
                  ? productLabel(
                      "sxb.ui.dividend.empty.no_runtime",
                      "No dividend runtime is active.",
                      "当前没有运行中的分红系统。")
                  : dividendReadError));
      return;
    }
    DividendUiPresenterV1.ProjectionV1 projection = dividendProjection.get();
    if (projection.state() != DividendUiPresenterV1.StateV1.READY) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              projection.state() == DividendUiPresenterV1.StateV1.NO_QUOTES
                  ? TradingFormContentV1.ToneV1.WARNING
                  : TradingFormContentV1.ToneV1.MUTED,
              dividendStateText(projection.state())));
    }
    if (dividendActionMessage != null) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              dividendActionMessageError
                  ? TradingFormContentV1.ToneV1.NEGATIVE
                  : TradingFormContentV1.ToneV1.POSITIVE,
              dividendActionMessage));
    }
    if (!projection.actions().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.INFO,
              productLabel("sxb.ui.dividend.announcements", "ANNOUNCEMENTS", "分红公告")));
      List<DividendUiProvider.DividendActionUiV1> actions = limited(projection.actions(), 4);
      for (DividendUiProvider.DividendActionUiV1 action : actions) {
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                action.quoteAvailable()
                    ? TradingFormContentV1.ToneV1.TEXT
                    : TradingFormContentV1.ToneV1.WARNING,
                instrumentDisplayName(action.instrumentId())
                    + "  "
                    + dividendActionStatusText(action.status())
                    + "  "
                    + productLabel("sxb.ui.dividend.announce_day", "ANNOUNCE", "公告日")
                    + " "
                    + StarsectorCampaignTime.gameDate(action.announceDay())
                    + "  "
                    + productLabel("sxb.ui.dividend.record_day", "RECORD", "记录日")
                    + " "
                    + StarsectorCampaignTime.gameDate(action.recordDay())
                    + "  "
                    + productLabel("sxb.ui.dividend.pay_day", "PAY", "支付日")
                    + " "
                    + StarsectorCampaignTime.gameDate(action.payDay())
                    + "  "
                    + productLabel("sxb.ui.dividend.per_share", "PER SHARE", "每股")
                    + " "
                    + money(action.amountPerShareMinorUnits())));
      }
      if (projection.actions().size() > actions.size()) {
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                label("sxb.ui.risk.more", "More")
                    + ": "
                    + (projection.actions().size() - actions.size())));
      }
    }
    if (!projection.claims().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.INFO,
              productLabel("sxb.ui.dividend.claims", "CLAIMS", "权益记录")));
      List<DividendUiProvider.DividendClaimUiV1> claims = limited(projection.claims(), 4);
      for (DividendUiProvider.DividendClaimUiV1 claim : claims) {
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                claim.direction() == DividendUiProvider.DividendDirectionUiV1.RECEIVABLE
                    ? TradingFormContentV1.ToneV1.POSITIVE
                    : TradingFormContentV1.ToneV1.NEGATIVE,
                instrumentDisplayName(claim.instrumentId())
                    + "  "
                    + dividendDirectionText(claim.direction())
                    + "  "
                    + productLabel("sxb.ui.orders.quantity", "QTY", "数量")
                    + " "
                    + claim.quantityUnits()
                    + "  "
                    + money(claim.amountMinorUnits())
                    + "  "
                    + productLabel("sxb.ui.dividend.record_day", "RECORD", "记录日")
                    + " "
                    + StarsectorCampaignTime.gameDate(claim.recordDay())));
      }
      if (projection.claims().size() > claims.size()) {
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                label("sxb.ui.risk.more", "More")
                    + ": "
                    + (projection.claims().size() - claims.size())));
      }
    }
    if (!projection.paymentItems().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.INFO,
              productLabel("sxb.ui.dividend.payments", "CURRENT PAYMENTS", "当前支付")));
      List<DividendUiPresenterV1.PaymentViewV1> payments = limited(projection.paymentItems(), 4);
      for (DividendUiPresenterV1.PaymentViewV1 payment : payments) {
        DividendUiProvider.DividendPaymentItemUiV1 item = payment.item();
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.BODY,
                payment.canPay()
                    ? TradingFormContentV1.ToneV1.TEXT
                    : TradingFormContentV1.ToneV1.MUTED,
                instrumentDisplayName(item.instrumentId())
                    + "  "
                    + dividendDirectionText(item.direction())
                    + "  "
                    + label("sxb.ui.column.remaining", "REMAINING")
                    + " "
                    + money(item.remainingAmountMinorUnits())
                    + "  "
                    + dividendReasonText(payment.reasonCode())));
        if (item.claimId().equals(pendingDividendClaimId)) {
          blocks.add(
              TradingFormContentV1.text(
                  TradingFormContentV1.TextRoleV1.CAPTION,
                  TradingFormContentV1.ToneV1.WARNING,
                  productLabel(
                      "sxb.ui.dividend.review.payment",
                      "Confirm this dividend payment? The ledger is authoritative.",
                      "确认执行本次分红支付？最终结果以账本为准。")));
          blocks.add(
              TradingFormContentV1.row(
                  30,
                  4,
                  TradingFormContentV1.buttonCell(
                      new TradingFormContentV1.ActionV1(
                          OPTION_DIVIDEND_CONFIRM,
                          label("sxb.ui.command.submit", "CONFIRM"),
                          true,
                          false,
                          TradingFormContentV1.ToneV1.ACCENT,
                          () -> buttonPressed(OPTION_DIVIDEND_CONFIRM)),
                      0.56f,
                      96),
                  TradingFormContentV1.buttonCell(
                      new TradingFormContentV1.ActionV1(
                          OPTION_DIVIDEND_CANCEL,
                          label("sxb.ui.command.cancel", "CANCEL"),
                          true,
                          false,
                          TradingFormContentV1.ToneV1.MUTED,
                          () -> buttonPressed(OPTION_DIVIDEND_CANCEL)),
                      0.44f,
                      80)));
        } else if (payment.canPay()) {
          String optionId = OPTION_DIVIDEND_PAY_PREFIX + item.claimId();
          blocks.add(
              TradingFormContentV1.row(
                  30,
                  4,
                  TradingFormContentV1.buttonCell(
                      new TradingFormContentV1.ActionV1(
                          optionId,
                          productLabel("sxb.ui.dividend.action.pay", "PAY", "支付")
                              + " "
                              + compactInstrumentName(
                                  instrumentDisplayName(item.instrumentId()), 18)
                              + " "
                              + money(item.remainingAmountMinorUnits()),
                          true,
                          false,
                          TradingFormContentV1.ToneV1.INFO,
                          () -> buttonPressed(optionId)),
                      1f,
                      132)));
        }
      }
      if (projection.paymentItems().size() > payments.size()) {
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                label("sxb.ui.risk.more", "More")
                    + ": "
                    + (projection.paymentItems().size() - payments.size())));
      }
    }
  }

  private String dividendStateText(DividendUiPresenterV1.StateV1 state) {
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

  private String dividendActionStatusText(DividendUiProvider.DividendActionStatusUiV1 status) {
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

  private String dividendDirectionText(DividendUiProvider.DividendDirectionUiV1 direction) {
    if (direction == DividendUiProvider.DividendDirectionUiV1.RECEIVABLE) {
      return productLabel("sxb.ui.dividend.direction.receivable", "RECEIVABLE", "应收");
    }
    return productLabel("sxb.ui.dividend.direction.payable", "PAYABLE", "应付");
  }

  private String dividendReasonText(String reasonCode) {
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

  /** 文本回退只展示摘要，不暴露 claim/hash，也不在文本路径合成支付按钮。 */
  private void renderDividendText(TextPanelAPI text) {
    if (!dividendUiProvider.isPresent()) {
      return;
    }
    text.addPara(productLabel("sxb.ui.dividend.title", "Dividends", "分红"), Color.CYAN);
    if (!dividendProjection.isPresent()) {
      text.addPara(
          dividendReadError == null
              ? productLabel(
                  "sxb.ui.dividend.empty.no_runtime",
                  "No dividend runtime is active.",
                  "当前没有运行中的分红系统。")
              : dividendReadError,
          Color.GRAY);
      return;
    }
    DividendUiPresenterV1.ProjectionV1 projection = dividendProjection.get();
    text.addPara(dividendStateText(projection.state()), Color.LIGHT_GRAY);
    for (DividendUiProvider.DividendActionUiV1 action : limited(projection.actions(), 4)) {
      text.addPara(
          instrumentDisplayName(action.instrumentId())
              + "  "
              + dividendActionStatusText(action.status())
              + "  "
              + productLabel("sxb.ui.dividend.pay_day", "PAY", "支付日")
              + " "
              + action.payDay()
              + "  "
              + productLabel("sxb.ui.dividend.per_share", "PER SHARE", "每股")
              + " "
              + money(action.amountPerShareMinorUnits()),
          Color.LIGHT_GRAY);
    }
    for (DividendUiPresenterV1.PaymentViewV1 payment : limited(projection.paymentItems(), 4)) {
      text.addPara(
          instrumentDisplayName(payment.item().instrumentId())
              + "  "
              + dividendDirectionText(payment.item().direction())
              + "  "
              + money(payment.item().remainingAmountMinorUnits())
              + "  "
              + dividendReasonText(payment.reasonCode()),
          payment.canPay() ? Color.GREEN : Color.GRAY);
    }
  }

  /** 诊断主区使用共享只读滚动态，不再按 Tooltip 高度截断技术详情和事件时间线。 */
  private ReadOnlyDataContentV1 diagnosticsMainContent(CommittedSnapshotV1 snapshot) {
    PersistenceStatusSummaryV1 status = safePersistenceStatus();
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            label("sxb.ui.diagnostic.runtime", "RUNTIME").toUpperCase(Locale.ROOT)));
    String clock = label("sxb.ui.diagnostic.not_available", "N/A");
    Optional<FillStagedCommitMarketStateV1> firstMarket =
        snapshot.markets().values().stream().findFirst();
    if (firstMarket.isPresent()) {
      clock =
          label("sxb.ui.chart.day", "DAY")
              + " "
              + firstMarket.get().snapshot().dayId()
              + "  "
              + label("sxb.ui.chart.axis", "TICK")
              + " "
              + firstMarket.get().snapshot().tick();
    }
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            label("sxb.ui.runtime.generation", "Generation")
                + " "
                + shortId(snapshot.observation().generationId().value())
                + "   "
                + clock
                + "   "
                + label("sxb.ui.status.data", "DATA")
                + " "
                + workstationDataStateText()));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            label("sxb.ui.diagnostic.field.last_runtime_error", "Last read error")
                + " "
                + (lastRuntimeFailureCode == null || lastRuntimeFailureCode.trim().isEmpty()
                    ? label("sxb.ui.diagnostic.overall.ok", "OK")
                    : lastRuntimeFailureCode)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            label("sxb.ui.diagnostic.persistence", "PERSISTENCE").toUpperCase(Locale.ROOT)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            status.writeAllowed()
                ? ReadOnlyDataContentV1.ToneV1.TEXT
                : ReadOnlyDataContentV1.ToneV1.WARNING,
            label("sxb.ui.diagnostic.state", "STATUS")
                + " "
                + status.statusCode()
                + "   "
                + label("sxb.ui.diagnostic.field.write_allowed", "WRITE")
                + " "
                + (status.writeAllowed()
                    ? label("sxb.ui.status.writable", "Writable")
                    : label("sxb.ui.status.read_only", "Read-only"))
                + "   "
                + label("sxb.ui.diagnostic.field.map_identity", "MAP")
                + " "
                + (status.mapIdentityStable()
                    ? label("sxb.ui.diagnostic.map_stable", "Map stable")
                    : label("sxb.ui.diagnostic.map_changed", "Map changed"))));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            label("sxb.ui.diagnostic.market_health", "MARKET HEALTH").toUpperCase(Locale.ROOT)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            diagnosticMarketStatusSummary(snapshot)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            label("sxb.ui.runtime.positions", "POSITION LOTS")
                + " "
                + snapshot.positionLots().size()
                + "   "
                + label("sxb.ui.orders.section", "ACTIVE ORDERS")
                + " "
                + snapshot.activeOrders().size()));
    appendDiagnosticsRiskTimelineBlocks(blocks, snapshot);
    if (displaySettings.showParticipantAttribution()) {
      Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(snapshot);
      if (selected.isPresent()) {
        new ParticipantAttributionPanelV1(localization, this.snapshot)
            .appendDiagnosticsBlocks(blocks, selected.get());
      }
    }
    if (testTools.enabled()) {
      testTools
          .activeScenarioSummary()
          .ifPresent(
              summary ->
                  blocks.add(
                      readOnlyText(
                          ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                          ReadOnlyDataContentV1.ToneV1.WARNING,
                          summary)));
    }
    return new ReadOnlyDataContentV1(
        Collections.<String>emptyList(),
        0,
        null,
        Collections.<ReadOnlyDataContentV1.ActionV1>emptyList(),
        blocks,
        null);
  }

  private void appendDiagnosticsRiskTimelineBlocks(
      List<ReadOnlyDataContentV1.BlockV1> blocks, CommittedSnapshotV1 snapshot) {
    RiskEventTimelineViewV1 timeline = riskTimeline(snapshot);
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            productLabel("sxb.ui.risk.timeline.title", "RISK & ORDER EVENTS", "风险与订单事件")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            readOnlyRiskTone(snapshot),
            productLabel("sxb.ui.risk.timeline.current", "CURRENT RISK", "当前风险")
                + "  "
                + currentRiskStateCode(snapshot)));
    if (timeline.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              productLabel(
                  "sxb.ui.risk.timeline.empty",
                  "No risk, market availability, or order events in this committed snapshot.",
                  "当前已提交快照没有风险、市场可用性或订单事件。")));
      return;
    }
    for (RiskEventTimelineViewV1.EventV1 event : timeline.events()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.CAPTION,
              readOnlyRiskEventTone(event.severity()),
              riskEventLine(event)));
    }
  }

  private String diagnosticMarketStatusSummary(CommittedSnapshotV1 snapshot) {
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

  private String workstationTradingLine() {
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

  private String persistenceStateText(PersistenceStatusSummaryV1 status) {
    return status.writeAllowed()
        ? label("sxb.ui.status.writable", "Writable")
        : label("sxb.ui.status.read_only", "Read-only");
  }

  private String workstationDataStateText() {
    if (isRuntimeViewStale()) {
      return label("sxb.ui.status.data_stale", "STALE");
    }
    return displaySnapshot().isPresent()
        ? label("sxb.ui.status.data_committed", "COMMITTED")
        : label("sxb.ui.status.data_unavailable", "UNAVAILABLE");
  }

  private String instrumentDisplayName(String instrumentId) {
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

  private String instrumentSectorName(String instrumentId) {
    return marketSectorDisplayName(instrumentSectorKey(instrumentId));
  }

  private String instrumentSectorKey(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company == null ? "SXB" : company.identity().normalizedSector();
  }

  private String marketSectorDisplayName(String sectorId) {
    if (sectorId == null || sectorId.isEmpty() || "SXB".equalsIgnoreCase(sectorId)) {
      return label("sxb.ui.sector.unclassified", "未分类");
    }
    return sectorDisplayName(sectorId);
  }

  /** 详情票据标题只在该页追加行业与代表商品，不改变目录正式显示名。 */
  private String instrumentBusinessTitle(String instrumentId) {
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

  private String companyIndustrySupplyText(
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

  private String classifiedCommodityText(
      CompanyLifecycleStateV1 company, String instrumentId, int maximumCommodities) {
    return classifiedCommoditySummary(company, instrumentId, maximumCommodities, false);
  }

  private String classifiedCommoditySummary(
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

  private String instrumentSectorCode(String instrumentId) {
    CompanyLifecycleStateV1 company = companyForInstrumentPresentation(instrumentId);
    return company == null ? "SXB" : sectorCode(company.identity().normalizedSector());
  }

  private String factionDisplayName(String factionId) {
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
  private void ensureInstrumentMetadataIndex() {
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

  private CompanyLifecycleStateV1 companyForInstrumentPresentation(String instrumentId) {
    ensureInstrumentMetadataIndex();
    return companyByInstrumentId.get(instrumentId);
  }

  private Optional<EconomyCompanyProjectionV1> companyFinancialProjectionForInstrument(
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

  private OptionalLong frozenSharesOutstandingUnits() {
    return SectorBourseModPlugin.campaignBootstrapSharesOutstandingUnits();
  }

  private Optional<CompanyFinancialProjectionReadViewV1> companyFinancialForDisplay(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1> valuation =
        companyValuationForDisplay(instrumentId, market);
    return valuation.isPresent()
        ? Optional.of(valuation.get().financial())
        : Optional.<CompanyFinancialProjectionReadViewV1>empty();
  }

  private OptionalLong companyMarketCapMinorUnits(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        companyFinancialForDisplay(instrumentId, market);
    return financial.isPresent() ? financial.get().marketCapMinorUnits() : OptionalLong.empty();
  }

  private String companyMarketCapText(String instrumentId, FillStagedCommitMarketStateV1 market) {
    OptionalLong marketCap = companyMarketCapMinorUnits(instrumentId, market);
    return marketCap.isPresent()
        ? money(marketCap.getAsLong())
        : label("sxb.ui.company.not_available", "N/A");
  }

  private String sharesText(long sharesOutstandingUnits) {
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

  private static String humanizeSector(String normalizedSector) {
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

  private String sectorDisplayName(String normalizedSector) {
    return label("sxb.ui.sector." + normalizedSector, humanizeSector(normalizedSector));
  }

  private String companyCategoryDisplayName(String categoryId) {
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

  private String catalogCompanyStatusText(CompanyCatalogEntryV1 entry) {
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

  private String catalogCompanyShortStatusText(CompanyCatalogEntryV1 entry) {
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

  private static String sectorCode(String normalizedSector) {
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

  private PersistenceStatusSummaryV1 safePersistenceStatus() {
    try {
      PersistenceStatusSummaryV1 status = persistenceStatusProvider.read();
      return status == null
          ? PersistenceStatusSummaryV1.unavailable("SXB-SAVE-STATUS-UNAVAILABLE")
          : status;
    } catch (RuntimeException | LinkageError failure) {
      return PersistenceStatusSummaryV1.unavailable("SXB-SAVE-STATUS-READ-FAILED");
    }
  }

  private TooltipMakerAPI addWorkstationElement(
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

  private String formatTestActionLabel(TerminalTestToolHost.Action action) {
    String value = label(action.labelKey(), action.fallbackLabel());
    Object[] args = action.formatArgs();
    return args.length == 0 ? value : String.format(Locale.ROOT, value, args);
  }

  private void drawWorkstationChart(float alphaMult) {
    if (!isCommodityWorkspaceActive()
        || !workstationChartVisible
        || workstationPosition == null
        || (!displaySnapshot().isPresent() && !isCommodityWorkspaceActive())
        || workstationChartInstrumentId == null) {
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = currentChartCandles();
    if (allCandles.isEmpty()) {
      return;
    }
    ensureChartViewport(workstationChartInstrumentId, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        allCandles.subList(chartViewport.startIndex(), chartViewport.endExclusive());
    long chartTick =
        isCommodityWorkspaceActive()
            ? selectedCommodityQuote().map(ProductQuoteUiProvider.ProductQuoteV1::tick).orElse(-1L)
            : displaySnapshot().isPresent()
                ? marketForInstrument(displaySnapshot().get(), workstationChartInstrumentId)
                    .map(value -> value.snapshot().tick())
                    .orElse(-1L)
                : -1L;
    if (allCandles.size() != lastLoggedChartPointCount
        || chartTick != lastLoggedChartTick
        || !workstationChartInstrumentId.equals(lastLoggedChartInstrumentId)) {
      lastLoggedChartPointCount = allCandles.size();
      lastLoggedChartTick = chartTick;
      lastLoggedChartInstrumentId = workstationChartInstrumentId;
      logUiDetailed(
          "chart instrument="
              + instrumentSectorCode(workstationChartInstrumentId)
              + " tick="
              + chartTick
              + " points="
              + allCandles.size()
              + " mode="
              + chartMode);
    }
    float absoluteX = workstationPosition.getX() + workstationChartX + 12f;
    float panelBottom =
        workstationPosition.getY()
            + workstationPosition.getHeight()
            - workstationChartY
            - workstationChartHeight;
    PriceChartVerticalBudgetV1 verticalBudget =
        PriceChartVerticalBudgetV1.resolve(
            workstationChartHeight,
            !isCommodityWorkspaceActive() && chartIndicator != PriceChartIndicatorV1.NONE,
            !isCommodityWorkspaceActive() && chartVolumeVisible);
    float chartBottom = panelBottom + verticalBudget.bottomInset();
    float chartTop = panelBottom + workstationChartHeight - verticalBudget.topInset();
    float chartWidth = Math.max(20f, workstationChartWidth - 112f);
    if (chartTop <= chartBottom) {
      return;
    }
    float indicatorHeight = verticalBudget.indicatorHeight();
    float volumeHeight = verticalBudget.volumeHeight();
    float volumeBottom = chartBottom + (indicatorHeight > 0f ? indicatorHeight + 6f : 0f);
    float chartPlotBottom = volumeBottom + (volumeHeight > 0f ? volumeHeight + 6f : 0f);
    if (chartPlotBottom >= chartTop) {
      return;
    }
    lastChartDrawX = absoluteX;
    lastChartDrawBottom = chartPlotBottom;
    lastChartDrawWidth = chartWidth;
    lastChartDrawHeight = chartTop - chartPlotBottom;
    PriceChartRenderSeriesV1 renderSeries = chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 priceRange = chartPriceRange(renderSeries);
    long minimum = priceRange.minimum();
    long span = priceRange.span();

    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT | GL11.GL_SCISSOR_BIT);
    GL11.glEnable(GL11.GL_SCISSOR_TEST);
    GL11.glScissor(
        Math.max(0, (int) absoluteX),
        Math.max(0, (int) chartBottom),
        Math.max(1, (int) chartWidth),
        Math.max(1, (int) (chartTop - chartBottom)));
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glLineWidth(runtimeLineWidth(1f));
    GL11.glBegin(GL11.GL_LINES);
    GL11.glColor4f(
        WORKSTATION_GRID.getRed() / 255f,
        WORKSTATION_GRID.getGreen() / 255f,
        WORKSTATION_GRID.getBlue() / 255f,
        alphaMult * 0.38f);
    for (int line = 0; line <= 4; line++) {
      float y = chartPlotBottom + (chartTop - chartPlotBottom) * line / 4f;
      GL11.glVertex2f(absoluteX, y);
      GL11.glVertex2f(absoluteX + chartWidth, y);
    }
    GL11.glColor4f(
        WORKSTATION_GRID.getRed() / 255f,
        WORKSTATION_GRID.getGreen() / 255f,
        WORKSTATION_GRID.getBlue() / 255f,
        alphaMult * 0.24f);
    for (int line = 1; line < 6; line++) {
      float x = absoluteX + chartWidth * line / 6f;
      GL11.glVertex2f(x, chartPlotBottom);
      GL11.glVertex2f(x, chartTop);
    }
    GL11.glEnd();
    GL11.glPopAttrib();
    boolean flatPriceSpan = renderSeries.minimumRaw() == renderSeries.maximumRaw();
    if (chartMode == ChartMode.CANDLE) {
      // 单样本或横盘也必须交给蜡烛绘制器，至少保留真实开收中点扩展后的实体和影线。
      drawCandleChart(
          visibleCandles,
          absoluteX,
          chartPlotBottom,
          chartWidth,
          chartTop - chartPlotBottom,
          minimum,
          span,
          alphaMult);
    } else if (visibleCandles.size() == 1) {
      // 单个已提交价格点没有横向跨度，绘制水平参考线，避免产生无限 GL 坐标或不可见的零长度线段。
      float y = chartPlotBottom + (chartTop - chartPlotBottom) * 0.5f;
      drawLine(absoluteX, y, absoluteX + chartWidth, y, WORKSTATION_ACCENT, alphaMult);
    } else {
      GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glColor4f(
          WORKSTATION_ACCENT.getRed() / 255f,
          WORKSTATION_ACCENT.getGreen() / 255f,
          WORKSTATION_ACCENT.getBlue() / 255f,
          alphaMult);
      GL11.glLineWidth(runtimeLineWidth(2f));
      GL11.glBegin(GL11.GL_LINE_STRIP);
      for (int index = 0; index < visibleCandles.size(); index++) {
        float x =
            PriceChartBarGeometryV1.centerX(absoluteX, chartWidth, visibleCandles.size(), index);
        float normalized =
            span == 0L ? 0.5f : (visibleCandles.get(index).close() - minimum) / (float) span;
        float y = chartPlotBottom + (chartTop - chartPlotBottom) * normalized;
        GL11.glVertex2f(x, y);
      }
      GL11.glEnd();
      GL11.glPopAttrib();
    }

    if (!flatPriceSpan) {
      drawMovingAverageChart(
          renderSeries,
          absoluteX,
          chartPlotBottom,
          chartWidth,
          chartTop - chartPlotBottom,
          minimum,
          span,
          alphaMult);
    }
    if (!isCommodityWorkspaceActive() && displaySnapshot().isPresent()) {
      drawChartEventMarkers(
          displaySnapshot().get(),
          workstationChartInstrumentId,
          chartViewport.startIndex(),
          chartViewport.endExclusive(),
          visibleCandles,
          absoluteX,
          chartPlotBottom,
          chartTop,
          chartWidth,
          minimum,
          span,
          alphaMult);
      drawChartOverlays(
          displaySnapshot().get(),
          workstationChartInstrumentId,
          chartTick,
          visibleCandles,
          absoluteX,
          chartPlotBottom,
          chartWidth,
          chartTop - chartPlotBottom,
          minimum,
          span,
          alphaMult);
    }
    if (chartCrosshairVisible) {
      drawLine(
          chartCrosshairX,
          chartPlotBottom,
          chartCrosshairX,
          chartTop,
          WORKSTATION_MUTED,
          alphaMult * 0.9f);
      drawLine(
          absoluteX,
          chartCrosshairY,
          absoluteX + chartWidth,
          chartCrosshairY,
          WORKSTATION_MUTED,
          alphaMult * 0.9f);
    }
    if (indicatorHeight > 0f) {
      drawTechnicalIndicator(
          renderSeries,
          chartIndicator,
          absoluteX,
          chartBottom,
          chartWidth,
          indicatorHeight,
          chartViewport.startIndex(),
          chartViewport.visiblePointCount(),
          alphaMult);
    }
    if (volumeHeight > 0f) {
      drawMarketActivityVolume(
          visibleCandles, absoluteX, volumeBottom, chartWidth, volumeHeight, alphaMult);
    }
    GL11.glDisable(GL11.GL_SCISSOR_TEST);
    GL11.glPopAttrib();
  }

  private void drawCandleChart(
      List<PriceChartProjectedSeriesV1.CandleV1> candles,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      long minimum,
      long span,
      float alphaMult) {
    float spacing = PriceChartBarGeometryV1.spacing(chartWidth, candles.size());
    float plotStart = chartX;
    float bodyWidth = PriceChartBarGeometryV1.candleBodyWidth(spacing);

    // 全量缩放时每条蜡烛仍绘制，但把每个蜡烛的 glPushAttrib/glBegin 合并成一次批处理。
    // 逐根 K 线调用两次独立绘制 helper，在 5000 根样本时会产生上万次状态切换。
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glLineWidth(runtimeLineWidth(1f));
    GL11.glBegin(GL11.GL_LINES);
    for (int direction : CANDLE_BATCH_DIRECTIONS) {
      Color color = directionColor(direction);
      GL11.glColor4f(
          color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, alphaMult);
      for (int index = 0; index < candles.size(); index++) {
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        if (candleDirection(candles, index) != direction) {
          continue;
        }
        float x = PriceChartBarGeometryV1.centerX(plotStart, chartWidth, candles.size(), index);
        float highY = chartY(candle.high(), chartBottom, chartHeight, minimum, span);
        float lowY = chartY(candle.low(), chartBottom, chartHeight, minimum, span);
        GL11.glVertex2f(x, lowY);
        GL11.glVertex2f(x, highY);
      }
    }
    GL11.glEnd();
    GL11.glBegin(GL11.GL_QUADS);
    for (int direction : CANDLE_BATCH_DIRECTIONS) {
      Color color = directionColor(direction);
      GL11.glColor4f(
          color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, alphaMult);
      for (int index = 0; index < candles.size(); index++) {
        PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
        if (candleDirection(candles, index) != direction) {
          continue;
        }
        float x = PriceChartBarGeometryV1.centerX(plotStart, chartWidth, candles.size(), index);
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
        GL11.glVertex2f(left, bodyBottom);
        GL11.glVertex2f(right, bodyBottom);
        GL11.glVertex2f(right, bodyBottom + bodyHeight);
        GL11.glVertex2f(left, bodyBottom + bodyHeight);
      }
    }
    GL11.glEnd();
    GL11.glPopAttrib();
  }

  /** 绘制模型市场活动量柱；量纲只用于图表比较，不能反向解释为可成交深度。 */
  private void drawMarketActivityVolume(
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
  private static int candleDirection(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, int index) {
    PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
    int direct = Long.compare(candle.close(), candle.open());
    if (direct != 0 || index <= 0) {
      return direct;
    }
    return Long.compare(candle.close(), candles.get(index - 1).close());
  }

  private static void drawMovingAverageChart(
      PriceChartRenderSeriesV1 series,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      long minimum,
      long span,
      float alphaMult) {
    int size = series.closes().size();
    drawMovingAverageSeries(
        series.movingAverage5(),
        WORKSTATION_MA5,
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        size,
        minimum,
        span,
        alphaMult);
    drawMovingAverageSeries(
        series.movingAverage10(),
        WORKSTATION_MA10,
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        size,
        minimum,
        span,
        alphaMult);
    drawMovingAverageSeries(
        series.movingAverage20(),
        WORKSTATION_MA20,
        chartX,
        chartBottom,
        chartWidth,
        chartHeight,
        size,
        minimum,
        span,
        alphaMult);
  }

  private static void drawMovingAverageSeries(
      List<OptionalLong> average,
      Color color,
      float chartX,
      float chartBottom,
      float chartWidth,
      float chartHeight,
      int size,
      long minimum,
      long span,
      float alphaMult) {
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glColor4f(
        color.getRed() / 255f, color.getGreen() / 255f, color.getBlue() / 255f, alphaMult * 0.92f);
    GL11.glLineWidth(runtimeLineWidth(1.4f));
    boolean drawing = false;
    for (int index = 0; index < average.size(); index++) {
      if (!average.get(index).isPresent()) {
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
      float x = PriceChartBarGeometryV1.centerX(chartX, chartWidth, size, index);
      float normalized =
          span == 0L ? 0.5f : (average.get(index).getAsLong() - minimum) / (float) span;
      GL11.glVertex2f(x, chartBottom + chartHeight * normalized);
    }
    if (drawing) {
      GL11.glEnd();
    }
    GL11.glPopAttrib();
  }

  private static void drawTechnicalIndicator(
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

  private static void drawMacd(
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
      Color color = value >= 0L ? WORKSTATION_UP : WORKSTATION_DOWN;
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

  private static void drawKdj(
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

  private static void drawOptionalSeries(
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

  private void ensureChartViewport(String instrumentId, int totalPoints) {
    if (!Objects.equals(chartViewInstrumentId, instrumentId)) {
      chartViewInstrumentId = instrumentId;
      chartViewport = PriceChartViewportV1.initial(totalPoints);
      chartViewportPreset = null;
      clearChartHover();
      return;
    }
    chartViewport = chartViewport.withTotalPoints(totalPoints);
    if (chartHoveredCandleIndex >= chartViewport.visiblePointCount()) {
      clearChartHover();
    }
  }

  private List<PriceChartProjectedSeriesV1.CandleV1> projectedChartCandles(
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
  private List<CommittedPriceSampleV1> committedPriceHistory(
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
  private List<PriceChartProjectedSeriesV1.CandleV1> currentChartCandles() {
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
  private List<PriceChartProjectedSeriesV1.CandleV1> projectedCommodityCandles(
      ProductQuoteUiProvider.ProductQuoteKeyV1 key) {
    if (!productQuoteView.isPresent() || !containsCommodity(productQuoteView.get(), key)) {
      return Collections.emptyList();
    }
    ProductQuoteUiProvider.ProductQuoteUiViewV1 view = productQuoteView.get();
    if (view == commodityChartProjectionView && chartPeriod == commodityChartProjectionPeriod) {
      return commodityChartProjectionCache;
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
    commodityChartProjectionPeriod = chartPeriod;
    commodityChartProjectionCache =
        PriceChartProjectedSeriesV1.project(
            samples, chartPeriod, ProductQuoteUiProvider.MAX_HISTORY_DAYS);
    return commodityChartProjectionCache;
  }

  /**
   * 复用同一蜡烛列表、可见窗口和副图选择的 MA/MACD/KDJ 派生序列。
   *
   * <p>刷新、十字光标和窗口重绘仍每帧发生，但纯指标计算只在快照、缩放或指标按钮变化时执行。
   */
  private PriceChartRenderSeriesV1 chartRenderSeries(
      List<PriceChartProjectedSeriesV1.CandleV1> candles) {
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
  private PriceChartPriceViewportV1.RangeV1 chartPriceRange(PriceChartRenderSeriesV1 series) {
    return chartPriceViewport.apply(series.renderMinimumRaw(), series.renderMaximumRaw());
  }

  private void pollChartPointerInput() {
    if (!isCommodityWorkspaceActive()) {
      chartDragActive = false;
      chartCrosshairVisible = false;
      return;
    }
    if (!workstationChartVisible
        || (!displaySnapshot().isPresent() && !isCommodityWorkspaceActive())
        || workstationChartInstrumentId == null
        || lastChartDrawWidth <= 0f
        || lastChartDrawHeight <= 0f) {
      chartDragActive = false;
      clearChartHover();
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles = currentChartCandles();
    if (candles.isEmpty()) {
      chartDragActive = false;
      clearChartHover();
      return;
    }
    ensureChartViewport(workstationChartInstrumentId, candles.size());
    float mouseX = Mouse.getX();
    float mouseY = Mouse.getY();
    boolean hovered =
        mouseX >= lastChartDrawX
            && mouseX <= lastChartDrawX + lastChartDrawWidth
            && mouseY >= lastChartDrawBottom
            && mouseY <= lastChartDrawBottom + lastChartDrawHeight;
    chartCrosshairVisible = hovered;
    if (hovered) {
      chartCrosshairX =
          Math.max(lastChartDrawX, Math.min(lastChartDrawX + lastChartDrawWidth, mouseX));
      chartCrosshairY =
          Math.max(
              lastChartDrawBottom, Math.min(lastChartDrawBottom + lastChartDrawHeight, mouseY));
      updateChartHoverData(candles, chartCrosshairX, chartCrosshairY);
      refreshChartReadoutLabel();
    } else if (!chartDragActive) {
      chartHoveredCandleIndex = -1;
      refreshChartReadoutLabel();
    }

    boolean leftDown = Mouse.isButtonDown(0);
    if (hovered && leftDown && !chartDragActive) {
      chartDragActive = true;
      chartDragLastPointerX = mouseX;
    } else if (!leftDown) {
      if (chartDragActive) {
        chartDragActive = false;
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
      }
    }
    if (!chartDragActive) {
      return;
    }
    float deltaX = mouseX - chartDragLastPointerX;
    chartDragLastPointerX = mouseX;
    if (deltaX == 0) {
      return;
    }
    float pixelsPerPoint =
        lastChartDrawWidth / Math.max(1f, chartViewport.visiblePointCount() - 1f);
    int points = Math.max(1, Math.round(Math.abs(deltaX) / pixelsPerPoint));
    PriceChartViewportV1 next =
        deltaX > 0 ? chartViewport.panOlder(points) : chartViewport.panNewer(points);
    if (!next.equals(chartViewport)) {
      chartViewport = next;
      if (hovered) {
        updateChartHoverData(candles, chartCrosshairX, chartCrosshairY);
      }
      refreshChartReadoutLabel();
      refreshChartAxisLabels();
      refreshChartPriceAxisLabels();
      refreshChartIndicatorLegendLabel();
    }
  }

  private void updateChartHoverData(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, float mouseX, float mouseY) {
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        candles.subList(chartViewport.startIndex(), chartViewport.endExclusive());
    float xRatio =
        Math.max(0f, Math.min(1f, (mouseX - lastChartDrawX) / Math.max(1f, lastChartDrawWidth)));
    if (chartMode == ChartMode.LINE) {
      int index =
          Math.min(
              visibleCandles.size() - 1,
              Math.round(xRatio * Math.max(0, visibleCandles.size() - 1)));
      chartHoveredCandleIndex = index;
      long value = visibleCandles.get(index).close();
      chartHoverOpenRaw = value;
      chartHoverHighRaw = value;
      chartHoverLowRaw = value;
      chartHoverCloseRaw = value;
      return;
    }
    float spacing = PriceChartBarGeometryV1.spacing(lastChartDrawWidth, visibleCandles.size());
    float plotStart = lastChartDrawX;
    if (mouseX < plotStart) {
      chartHoveredCandleIndex = -1;
      return;
    }
    int index =
        Math.min(
            visibleCandles.size() - 1,
            (int) Math.floor((mouseX - plotStart) / Math.max(1f, spacing)));
    PriceChartProjectedSeriesV1.CandleV1 candle = visibleCandles.get(Math.max(0, index));
    chartHoveredCandleIndex = index;
    chartHoverOpenRaw = candle.open();
    chartHoverHighRaw = candle.high();
    chartHoverLowRaw = candle.low();
    chartHoverCloseRaw = candle.close();
  }

  /** 在真实蜡烛桶上绘制公开事件三角；事件压力不参与价格或订单计算。 */
  private void drawChartEventMarkers(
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
    if (chartEventSnapshot != snapshot
        || !Objects.equals(chartEventInstrumentId, instrumentId)
        || chartEventPeriod != chartPeriod
        || chartEventStartIndex != startIndex
        || chartEventEndExclusive != endExclusive) {
      chartEventSnapshot = snapshot;
      chartEventInstrumentId = instrumentId;
      chartEventPeriod = chartPeriod;
      chartEventStartIndex = startIndex;
      chartEventEndExclusive = endExclusive;
      chartEventMarkerCache =
          PriceChartEventMarkerProjectionV1.project(
              visibleCandles, chartEventInputs(snapshot, instrumentId));
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glBegin(GL11.GL_TRIANGLES);
    for (PriceChartEventMarkerProjectionV1.MarkerV1 marker : chartEventMarkerCache) {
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
              ? WORKSTATION_BUY
              : marker.netPressureBps() < 0L ? WORKSTATION_SELL : WORKSTATION_ACCENT;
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

  private List<PriceChartEventMarkerProjectionV1.InputV1> chartEventInputs(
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

  private void drawChartOverlays(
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
    if (chartOverlaySnapshot != snapshot
        || !Objects.equals(chartOverlayInstrumentId, instrumentId)
        || chartOverlayPointCount != visibleCandles.size()
        || chartOverlayTick != currentTick
        || chartOverlayPeriod != chartPeriod) {
      Optional<FillStagedCommitMarketStateV1> market = marketForInstrument(snapshot, instrumentId);
      long currentDayId = market.map(value -> value.snapshot().dayId()).orElse(-1L);
      chartOverlaySnapshot = snapshot;
      chartOverlayInstrumentId = instrumentId;
      chartOverlayPointCount = visibleCandles.size();
      chartOverlayTick = currentTick;
      chartOverlayPeriod = chartPeriod;
      chartOverlayCache =
          currentDayId < 0L
              ? Collections.<PriceChartOverlayProjectionV1.OverlayV1>emptyList()
              : PriceChartOverlayProjectionV1.project(
                  instrumentId,
                  currentDayId,
                  currentTick,
                  chartOverlayInputs(snapshot, instrumentId));
    }
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays = chartOverlayCache;
    for (PriceChartOverlayProjectionV1.OverlayV1 overlay : overlays) {
      long rawPrice = overlay.priceRaw();
      if (rawPrice < minimum || rawPrice > minimum + span) {
        continue;
      }
      float y = chartY(rawPrice, chartBottom, chartHeight, minimum, span);
      Color color = chartOverlayColor(overlay.kind());
      if (overlay.kind().marker()) {
        int candleIndex = markerCandleIndex(visibleCandles, overlay);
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
            chartOverlayCode(overlay.kind()),
            chartX + chartWidth - 29f,
            Math.min(chartBottom + chartHeight - 7f, y + 2f),
            color,
            alphaMult);
      }
    }
  }

  private List<PriceChartOverlayProjectionV1.InputV1> chartOverlayInputs(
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

  private static PriceChartOverlayProjectionV1.Kind chartFillKind(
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

  private static Color chartOverlayColor(PriceChartOverlayProjectionV1.Kind kind) {
    switch (kind) {
      case CURRENT_PRICE:
        return WORKSTATION_ACCENT;
      case POSITION_COST:
        return WORKSTATION_INFO;
      case LIQUIDATION:
      case RISK_FILL:
        return WORKSTATION_SELL;
      case STOP_TRIGGER:
        return WORKSTATION_WARM;
      case TAKE_PROFIT:
        return WORKSTATION_BUY;
      case LIMIT_BUY:
      case BUY_FILL:
        return WORKSTATION_BUY;
      case LIMIT_SELL:
      case SELL_FILL:
        return WORKSTATION_SELL;
      default:
        throw new AssertionError("unreachable chart overlay kind");
    }
  }

  private static int markerCandleIndex(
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

  private static String chartOverlayCode(PriceChartOverlayProjectionV1.Kind kind) {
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

  private static void drawChartOverlayLine(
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

  private void drawChartOverlayCode(String code, float x, float y, Color color, float alphaMult) {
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
  private void drawChartTradeMarker(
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
  private static void drawChartMarkerGlyph(String code, float x, float y, float alphaMult) {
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

  private static OptionalLong averagePositionCostRaw(
      CommittedSnapshotV1 snapshot, String instrumentId) {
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

  private void clearChartHover() {
    chartCrosshairVisible = false;
    chartHoveredCandleIndex = -1;
    refreshChartReadoutLabel();
  }

  private String chartReadoutText() {
    // 玩家抬头只保留均线读数；视口范围与模型活动量属于内部诊断，不再暴露到界面。
    return chartMovingAverageText();
  }

  private void refreshChartIndicatorLegendLabel() {
    if (chartIndicatorLegendLabel == null) {
      return;
    }
    String text = chartIndicatorLegendText();
    if (!text.equals(chartIndicatorLegendLabel.getText())) {
      chartIndicatorLegendLabel.setText(text);
    }
  }

  private String chartIndicatorLegendText() {
    if (isCommodityWorkspaceActive()) {
      ProductQuoteUiProvider.ProductQuoteUiViewV1 view = productQuoteView.orElse(null);
      return productLabel("sxb.ui.commodity.chart.real_daily", "REAL DAILY OHLC", "真实日线 OHLC")
          + "   "
          + productLabel("sxb.ui.commodity.daily_bars", "DAILY BARS", "日线")
          + " "
          + (view == null ? 0 : view.history().size())
          + "   "
          + productLabel("sxb.ui.commodity.no_volume_short", "NO VOLUME", "无成交量");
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

  private static String lastIndicatorValue(List<OptionalLong> values, boolean priceRaw) {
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

  private String chartPeriodText() {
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

  private String chartQuickPeriodText(PriceChartPeriodV1 period) {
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

  private static PriceChartPeriodV1 nextChartPeriod(PriceChartPeriodV1 current) {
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
  private PriceChartPeriodV1 normalizeRequestedChartPeriod(PriceChartPeriodV1 requested) {
    if (isCommodityWorkspaceActive()) {
      return isCommodityChartPeriod(requested) ? requested : PriceChartPeriodV1.DAY;
    }
    return requested == PriceChartPeriodV1.TICK || requested == PriceChartPeriodV1.FIVE_DAY
        ? PriceChartPeriodV1.DAY
        : requested;
  }

  private String chartIndicatorText() {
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

  private static PriceChartIndicatorV1 nextChartIndicator(PriceChartIndicatorV1 current) {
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

  private String chartMovingAverageText() {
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
    return "   MA5 "
        + lastIndicatorValue(series.movingAverage5(), true)
        + "   MA10 "
        + lastIndicatorValue(series.movingAverage10(), true)
        + "   MA20 "
        + lastIndicatorValue(series.movingAverage20(), true);
  }

  private void refreshChartReadoutLabel() {
    if (chartReadoutLabel == null
        || (!displaySnapshot().isPresent() && !isCommodityWorkspaceActive())) {
      return;
    }
    String text = chartReadoutText();
    if (!text.equals(chartReadoutLabel.getText())) {
      chartReadoutLabel.setText(text);
    }
  }

  private List<LabelAPI> buildChartAxisLabels(
      float x,
      float y,
      float width,
      float height,
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles,
      PriceChartVerticalBudgetV1 verticalBudget) {
    List<PriceChartAxisModelV1.AxisTickV1> ticks = chartAxisTicks(visibleCandles);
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
              chartAxisText(ticks.get(index)),
              WORKSTATION_MUTED,
              false));
    }
    return labels;
  }

  private void refreshChartAxisLabels() {
    if (chartAxisLabels.isEmpty()
        || (!displaySnapshot().isPresent() && !isCommodityWorkspaceActive())
        || workstationChartInstrumentId == null) {
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = currentChartCandles();
    if (allCandles.isEmpty()) {
      return;
    }
    ensureChartViewport(workstationChartInstrumentId, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        allCandles.subList(chartViewport.startIndex(), chartViewport.endExclusive());
    List<PriceChartAxisModelV1.AxisTickV1> ticks = chartAxisTicks(visibleCandles);
    int count = Math.min(chartAxisLabels.size(), ticks.size());
    for (int index = 0; index < count; index++) {
      String text = chartAxisText(ticks.get(index));
      LabelAPI label = chartAxisLabels.get(index);
      if (!text.equals(label.getText())) {
        label.setText(text);
      }
    }
  }

  /** 可见窗口或缩放变化时同步右侧价格锚点，避免网格已经变化而文字仍停在旧范围。 */
  private void refreshChartPriceAxisLabels() {
    if (chartPriceAxisLabels.size() != 3
        || (!displaySnapshot().isPresent() && !isCommodityWorkspaceActive())
        || workstationChartInstrumentId == null) {
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = currentChartCandles();
    if (allCandles.isEmpty()) {
      return;
    }
    ensureChartViewport(workstationChartInstrumentId, allCandles.size());
    PriceChartRenderSeriesV1 series = chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 range = chartPriceRange(series);
    long minimum = range.minimum();
    long maximum = range.maximum();
    String[] values = {
      priceText(Price.ofRaw(maximum)),
      priceText(Price.ofRaw(minimum + (maximum - minimum) / 2L)),
      priceText(Price.ofRaw(minimum))
    };
    for (int index = 0; index < values.length; index++) {
      LabelAPI label = chartPriceAxisLabels.get(index);
      if (!values[index].equals(label.getText())) {
        label.setText(values[index]);
      }
    }
  }

  private static List<PriceChartAxisModelV1.AxisTickV1> chartAxisTicks(
      List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles) {
    if (visibleCandles == null || visibleCandles.isEmpty()) {
      return Collections.emptyList();
    }
    return PriceChartAxisModelV1.project(
        visibleCandles, 0, visibleCandles.size(), Math.min(3, visibleCandles.size()));
  }

  private static String chartAxisText(PriceChartAxisModelV1.AxisTickV1 tick) {
    return campaignDateText(tick.dayId());
  }

  private static String campaignDateText(long dayId) {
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

  private String chartHelpText() {
    return chartPeriodText()
        + "  |  "
        + label("sxb.ui.chart.help", "Ctrl+wheel XY · Shift+wheel X · wheel Y · drag");
  }

  private static long saturatedAdd(long left, long right) {
    return left >= Long.MAX_VALUE - right ? Long.MAX_VALUE : left + right;
  }

  private static float chartY(
      long value, float chartBottom, float chartHeight, long minimum, long span) {
    float normalized = span == 0L ? 0.5f : (value - minimum) / (float) span;
    return chartBottom + chartHeight * normalized;
  }

  private static void drawFilledRect(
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
  private static void drawFilledRoundedRect(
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

  private static void drawRoundedCornerVertices(
      float centerX, float centerY, float radius, float startDegrees, float endDegrees) {
    final int segments = 4;
    for (int index = 0; index <= segments; index++) {
      double angle = Math.toRadians(startDegrees + (endDegrees - startDegrees) * index / segments);
      GL11.glVertex2f(
          centerX + (float) Math.cos(angle) * radius, centerY + (float) Math.sin(angle) * radius);
    }
  }

  private static void drawLine(
      float x1, float y1, float x2, float y2, Color color, float alphaMult) {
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
  private static void drawGradientDashedHorizontalLine(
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

  private Optional<CommittedSnapshotV1> renderRuntimeSession(TextPanelAPI text) {
    try {
      Optional<? extends TradingRuntimeSessionV1> runtimeOptional = runtimeProvider.read();
      if (!runtimeOptional.isPresent()) {
        committedRuntimeRevision = null;
        renderedRuntime = Optional.empty();
        lastRuntimeFailureCode = "SXB-UI-RUNTIME-UNAVAILABLE";
        if (text != null) {
          text.addPara(
              label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
              Color.ORANGE);
        }
        return Optional.empty();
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
      if (text != null) {
        CashTradingAccountReadViewV1 account = snapshot.account();
        Optional<FillStagedCommitMarketStateV1> market = selectedMarket(snapshot);
        int positions = snapshot.positionLots().size();
        int activeOrders = snapshot.activeOrders().size();
        text.addPara(
            label("sxb.ui.runtime.section", "Trading session")
                + " | "
                + label("sxb.ui.status.data", "DATA")
                + " "
                + workstationDataStateText(),
            Color.CYAN);
        if (showsAccountSummary()) {
          text.addPara(
              label("sxb.ui.runtime.account", "Account")
                  + " | "
                  + label("sxb.ui.runtime.cash_balance", "Cash balance")
                  + ": "
                  + money(account.cashFree().minorUnits())
                  + " | "
                  + label("sxb.ui.runtime.reserved", "Reserved cash")
                  + ": "
                  + money(account.orderReserved().minorUnits())
                  + " | "
                  + label("sxb.ui.runtime.position_value", "Position value")
                  + ": "
                  + money(snapshot.positionValueMinorUnits()));
          text.addPara(
              label("sxb.ui.runtime.positions", "Position lots")
                  + ": "
                  + positions
                  + " | "
                  + label("sxb.ui.runtime.active_orders", "Active orders")
                  + ": "
                  + activeOrders);
        }
        if (showsRisk()) {
          renderRisk(text, snapshot);
        }
        if (navigation.current() == WorkspaceId.MARKETS
            && assetFilter != AssetFilter.FUTURES
            && snapshot.markets().size() > 1) {
          renderMarketDirectory(text, snapshot);
        }
        if (assetFilter == AssetFilter.FUTURES) {
          renderCommodityDirectoryText(text);
        }
        if (isCommodityDetailActive()) {
          renderCommodityQuoteText(text);
        } else if (!isCommodityWorkspaceActive() && market.isPresent() && showsQuote()) {
          FillStagedCommitMarketStateV1 state = market.get();
          text.addPara(
              label("sxb.ui.runtime.instrument", "Instrument")
                  + ": "
                  + instrumentDisplayName(state.snapshot().instrumentId())
                  + " | "
                  + label("sxb.ui.runtime.reference_price", "Reference price")
                  + ": "
                  + money(state.snapshot().cleanMark().raw())
                  + " | "
                  + label("sxb.ui.runtime.bid", "Bid")
                  + ": "
                  + money(state.snapshot().bid().raw())
                  + " | "
                  + label("sxb.ui.runtime.ask", "Ask")
                  + ": "
                  + money(state.snapshot().ask().raw()));
          renderPriceChange(text, snapshot, state);
        }
        if (navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
          renderCompanyResearch(text, snapshot, runtime);
        }
        if (showsOrders()) {
          renderActiveOrders(text, snapshot.activeOrders());
        }
        if (navigation.current() == WorkspaceId.ORDERS) {
          renderRecentFills(text, snapshot.account().recentFills());
        }
      }
      return Optional.of(snapshot);
    } catch (RuntimeException | LinkageError failure) {
      committedRuntimeRevision = null;
      renderedRuntime = Optional.empty();
      lastRuntimeFailureCode = runtimeFailureCode(failure);
      SectorBourseDiagnosticLog.warnWithReason(
          LOG, "SXB-UI-RUNTIME-READ", "runtime snapshot", failure);
      if (text != null) {
        text.addPara(
            label("sxb.ui.runtime.error", "The trading service status is temporarily unreadable."),
            Color.ORANGE);
      }
      // 返回空值会主动禁用预览、提交和撤单选项；回退到旧快照会让玩家基于运行时已无法证明有效的状态交易。
      return Optional.empty();
    }
  }

  /** 把运行时异常压成检查器可显示的稳定短码，不把完整消息带进绘制层。 */
  private static String runtimeFailureCode(Throwable failure) {
    for (Throwable current = failure; current != null; current = current.getCause()) {
      if (current instanceof LiveRuntimeClientException) {
        return ((LiveRuntimeClientException) current).diagnosticCode();
      }
    }
    return "SXB-UI-RUNTIME-READ";
  }

  /** 返回可用于只读展示的快照；权威读取失败时允许继续展示最后一次已提交画面。 */
  private Optional<CommittedSnapshotV1> displaySnapshot() {
    return RuntimeSnapshotDisplayPolicyV1.display(runtimeSnapshot, displayRuntimeSnapshot);
  }

  /** 返回仅供展示元数据使用的运行时，不用于命令构造。 */
  private Optional<TradingRuntimeSessionV1> displayRuntimeSession() {
    return runtimeSnapshot.isPresent() ? renderedRuntime : displayRuntime;
  }

  /** 当前权威快照缺失但存在可展示快照时，界面处于过期只读状态。 */
  private boolean isRuntimeViewStale() {
    return RuntimeSnapshotDisplayPolicyV1.isStale(runtimeSnapshot, displayRuntimeSnapshot);
  }

  private void ensureSelectedMarket(CommittedSnapshotV1 snapshot) {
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
  private void selectInstrument(String instrumentId) {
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

  private Optional<FillStagedCommitMarketStateV1> selectedMarket(CommittedSnapshotV1 snapshot) {
    if (selectedInstrumentId != null) {
      FillStagedCommitMarketStateV1 selected = snapshot.markets().get(selectedInstrumentId);
      if (selected != null) {
        return Optional.of(selected);
      }
    }
    return snapshot.primaryMarket();
  }

  private boolean showsAccountSummary() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.ORDERS || workspace == WorkspaceId.ACCOUNT;
  }

  private boolean showsRisk() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.ACCOUNT;
  }

  private boolean showsQuote() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.INSTRUMENT || workspace == WorkspaceId.COMPANY_RESEARCH;
  }

  private boolean showsOrders() {
    WorkspaceId workspace = navigation.current();
    return workspace == WorkspaceId.ORDERS;
  }

  private void renderCompanyResearch(
      TextPanelAPI text, CommittedSnapshotV1 runtimeState, TradingRuntimeSessionV1 runtime) {
    Optional<CompanyCatalogEntryV1> catalogCompany = selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      CompanyCatalogEntryV1 entry = catalogCompany.get();
      text.addPara(catalogCompanyDisplayName(entry, localization.requestedLocale()), Color.CYAN);
      text.addPara(
          productLabel(
              "sxb.ui.company.catalog_unavailable",
              "Catalog candidate only. No listed instrument, market, equity or news evidence "
                  + "exists in the current save.",
              "仅为目录候选；当前存档没有对应的上市标的、市场、股本或资讯证据。"),
          Color.LIGHT_GRAY);
      return;
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(runtimeState);
    if (market.isPresent()) {
      text.addPara(
          label("sxb.ui.company.subject", "Research subject")
              + ": "
              + instrumentDisplayName(market.get().snapshot().instrumentId()),
          Color.CYAN);
      renderCompanyLifecycle(text, runtimeState, market.get());
    }
    if (!snapshot.isPresent()) {
      text.addPara(
          label("sxb.ui.company.economy_unavailable", "Campaign company evidence is unavailable."),
          Color.ORANGE);
      return;
    }
    GameEconomySnapshot economy = snapshot.get();
    text.addPara(
        label("sxb.ui.company.classified_industries", "Classified industries")
            + ": "
            + economy.classification().classifiedCount()
            + " | "
            + label("sxb.ui.company.unclassified_industries", "Unclassified")
            + ": "
            + economy.classification().unclassifiedCount()
            + " | "
            + label("sxb.ui.company.classification_conflicts", "Conflicts")
            + ": "
            + economy.classification().conflictCount());
    if (!economy.industryIds().isEmpty()) {
      text.addPara(
          label("sxb.ui.company.detected_industries", "Detected industries")
              + ": "
              + joinLimited(economy.industryIds(), displaySettings.visibleIndustryLimit()));
    }
  }

  private void renderCompanyLifecycle(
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
          label(
              "sxb.ui.company.position_unavailable", "Committed position quantity is unavailable."),
          Color.ORANGE);
      return;
    }
    boolean companyPresent = companyForInstrumentPresentation(instrumentId) != null;
    text.addPara(
        label("sxb.ui.company.lifecycle_status", "Lifecycle")
            + ": "
            + instrumentStatusText(lifecycle.instrumentStatus())
            + (companyPresent ? "" : " (market-only)")
            + " | "
            + label("sxb.ui.company.execution_status", "Execution")
            + ": "
            + availabilityText(lifecycle.availability())
            + " | "
            + label("sxb.ui.company.position_units", "Position")
            + ": "
            + positionUnits.getAsLong()
            + " | "
            + label("sxb.ui.company.active_orders", "Active orders")
            + ": "
            + lifecycle.activeOrderCount());
    if (lifecycle.blockedByActiveOrders()) {
      text.addPara(
          label(
              "sxb.ui.company.settlement_blocked_orders",
              "Cash settlement is blocked by active orders."),
          Color.ORANGE);
    } else if (lifecycle.cashSettlementReady()) {
      text.addPara(
          label(
              "sxb.ui.company.settlement_ready",
              "Position is ready for the cash-termination workflow."),
          Color.YELLOW);
    } else if (lifecycle.noResidualPosition()) {
      text.addPara(
          label(
              "sxb.ui.company.settlement_no_position",
              "No player position remains for termination settlement."),
          Color.LIGHT_GRAY);
    } else if (lifecycle.settled()) {
      text.addPara(
          label("sxb.ui.company.settlement_settled", "Instrument settlement is complete."),
          Color.GREEN);
    }
  }

  private boolean terminationSettlementReady(CommittedSnapshotV1 current) {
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

  private void renderCommodityDirectoryText(TextPanelAPI text) {
    text.addPara(productLabel("sxb.ui.commodity.list.title", "COMMODITIES", "商品"), Color.CYAN);
    if (!productQuoteProvider.isPresent()) {
      text.addPara(
          productLabel(
              "sxb.ui.commodity.provider_unavailable",
              "Commodity quote provider is unavailable.",
              "商品报价接口不可用。"),
          Color.ORANGE);
      return;
    }
    if (!productQuoteView.isPresent()) {
      text.addPara(
          productQuoteReadError == null
              ? productLabel(
                  "sxb.ui.commodity.collecting",
                  "Collecting real commodity quotes. No synthetic rows are shown.",
                  "正在收集真实商品报价，不显示合成数据。")
              : productQuoteReadError,
          Color.LIGHT_GRAY);
      return;
    }
    for (ProductQuoteUiProvider.ProductQuoteV1 quote :
        limited(productQuoteView.get().quotes(), displaySettings.visibleMarketLimit())) {
      text.addPara(
          commodityDisplayName(quote.key())
              + " | "
              + productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
              + " "
              + commodityTickText(quote.gameDay(), quote.tick())
              + " | "
              + productLabel("sxb.ui.runtime.bid", "BID", "买价")
              + " "
              + optionalPriceText(quote.bidRaw())
              + " | "
              + productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
              + " "
              + optionalPriceText(quote.askRaw())
              + " | "
              + productLabel("sxb.ui.commodity.mid", "MID", "中间价")
              + " "
              + priceText(Price.ofRaw(quote.midRaw()))
              + " | "
              + productLabel("sxb.ui.commodity.markets", "MARKETS", "参与市场")
              + " "
              + quote.marketCount(),
          Color.LIGHT_GRAY);
    }
  }

  private void renderCommodityQuoteText(TextPanelAPI text) {
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = selectedCommodityQuote();
    if (!selected.isPresent()) {
      text.addPara(
          productQuoteReadError == null
              ? productLabel(
                  "sxb.ui.commodity.read_unavailable",
                  "The selected commodity quote is unavailable.",
                  "所选商品报价不可用。")
              : productQuoteReadError,
          Color.ORANGE);
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 quote = selected.get();
    text.addPara(commodityDisplayName(quote.key()), Color.CYAN);
    text.addPara(
        productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
            + " "
            + commodityTickText(quote.gameDay(), quote.tick())
            + " | "
            + productLabel("sxb.ui.runtime.bid", "BID", "买价")
            + " "
            + optionalPriceText(quote.bidRaw())
            + " | "
            + productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
            + " "
            + optionalPriceText(quote.askRaw())
            + " | "
            + productLabel("sxb.ui.commodity.mid", "MID", "中间价")
            + " "
            + priceText(Price.ofRaw(quote.midRaw())),
        Color.LIGHT_GRAY);
    text.addPara(
        productLabel("sxb.ui.commodity.markets", "MARKETS", "参与市场")
            + " "
            + quote.marketCount()
            + " | "
            + productLabel("sxb.ui.commodity.real_daily_bars", "REAL DAILY BARS", "真实日线")
            + " "
            + (productQuoteView.isPresent() ? productQuoteView.get().history().size() : 0),
        Color.LIGHT_GRAY);
    text.addPara(
        productLabel("sxb.ui.commodity.quantity", "QUANTITY", "数量")
            + " "
            + commodityQuantityDraft
            + " | "
            + productLabel("sxb.ui.commodity.cash_settled", "CASH-SETTLED", "现金结算"),
        Color.CYAN);
    Optional<LiveRuntimeClientV1.CommodityBookPositionV1> position = selectedCommodityPosition();
    if (position.isPresent()) {
      text.addPara(
          productLabel("sxb.ui.commodity.position", "LONG POSITION", "多头持仓")
              + " "
              + position.get().quantity().units()
              + " | "
              + productLabel("sxb.ui.commodity.entry", "ENTRY", "开仓")
              + " "
              + priceText(position.get().entryPrice())
              + " | "
              + productLabel("sxb.ui.commodity.expiry", "EXPIRY", "到期")
              + " "
              + StarsectorCampaignTime.gameDate(position.get().contract().expiryGameDay()),
          Color.LIGHT_GRAY);
    } else if (commodityBookReadError != null) {
      text.addPara(commodityBookReadError, Color.GRAY);
    }
    if (commodityPreview.isPresent()) {
      LiveRuntimeClientV1.CommodityTradePreviewV1 preview = commodityPreview.get();
      text.addPara(
          (commodityPreviewClose
                  ? productLabel(
                      "sxb.ui.commodity.close_preview", "FIFO CLOSE PREVIEW", "FIFO 平仓预览")
                  : productLabel("sxb.ui.commodity.open_preview", "LONG OPEN PREVIEW", "多头开仓预览"))
              + " | "
              + productLabel("sxb.ui.commodity.notional", "NOTIONAL", "名义金额")
              + " "
              + money(preview.notional().minorUnits())
              + " | "
              + productLabel("sxb.ui.commodity.fee", "FEE", "手续费")
              + " "
              + money(preview.fee().minorUnits())
              + " | "
              + productLabel("sxb.ui.commodity.cash_delta", "CASH", "现金变化")
              + " "
              + signedMoney(preview.cashDelta().minorUnits()),
          Color.CYAN);
    }
    if (commodityActionMessage != null) {
      text.addPara(
          commodityActionMessage, commodityActionMessageError ? Color.ORANGE : Color.GREEN);
    }
  }

  private void renderMarketDirectory(TextPanelAPI text, CommittedSnapshotV1 runtimeState) {
    text.addPara(label("sxb.ui.runtime.markets", "Available markets"), Color.CYAN);
    for (String instrumentId :
        limited(
            new ArrayList<String>(runtimeState.markets().keySet()),
            displaySettings.visibleMarketLimit())) {
      FillStagedCommitMarketStateV1 market = runtimeState.markets().get(instrumentId);
      String marker = instrumentId.equals(selectedInstrumentId) ? "> " : "  ";
      text.addPara(
          marker
              + instrumentDisplayName(instrumentId)
              + " | "
              + label("sxb.ui.runtime.bid", "Bid")
              + ": "
              + money(market.snapshot().bid().raw())
              + " | "
              + label("sxb.ui.runtime.ask", "Ask")
              + ": "
              + money(market.snapshot().ask().raw())
              + " | "
              + instrumentStatusText(market.instrumentStatus())
              + " | "
              + availabilityText(market.availability()));
    }
  }

  private void renderPriceChange(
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
        label("sxb.ui.runtime.change", "Change") + ": " + sign + money(delta),
        directionColor(delta));
  }

  private Color directionColor(long delta) {
    if (delta == 0L) {
      return Color.LIGHT_GRAY;
    }
    return delta > 0L ? WORKSTATION_UP : WORKSTATION_DOWN;
  }

  private static void applyDirectionColorConvention(
      TerminalDisplaySettingsV1 settings, TerminalLocalization localization) {
    String locale = localization == null ? "" : localization.requestedLocale();
    UiTheme.activateDirectionConvention(settings.directionColorConvention(), locale);
    UiTheme.Colors colors = UiTheme.defaults().colors();
    Color up = new Color(colors.positive(), true);
    Color down = new Color(colors.negative(), true);
    WORKSTATION_UP = up;
    WORKSTATION_DOWN = down;
    WORKSTATION_BUY = up;
    WORKSTATION_SELL = down;
  }

  private String instrumentStatusText(InstrumentStatus status) {
    return PlayerFacingCopyV1.instrumentStatus(status, this::productLabel);
  }

  private String instrumentStatusWithReason(FillStagedCommitMarketStateV1 market) {
    if (market.instrumentStatus() == InstrumentStatus.SUSPENDED
        && !market.participantContext().isPresent()) {
      return label("sxb.ui.status.suspended_no_economy", "SUSPENDED / NO CURRENT ECONOMY COVERAGE");
    }
    return instrumentStatusText(market.instrumentStatus());
  }

  private String orderTypeText(OrderType type) {
    return PlayerFacingCopyV1.orderType(type, this::productLabel);
  }

  private String orderTimeInForceText(TimeInForce value) {
    return PlayerFacingCopyV1.timeInForce(value, this::productLabel);
  }

  private String orderExecutionSuffix(OrderV2 order) {
    return order.fillPolicy() == OrderFillPolicy.REMAINING_ACTIVE
        ? "·" + label("sxb.ui.orders.batch_short", "智能")
        : "";
  }

  private String sideText(OrderSide side) {
    return PlayerFacingCopyV1.orderSide(side, this::productLabel);
  }

  private String orderCommandStatusText(OrderCommandStatusV1 status) {
    return PlayerFacingCopyV1.orderCommandStatus(status, this::productLabel);
  }

  private String riskStatusText(StockRiskStatusV1 status) {
    return PlayerFacingCopyV1.riskStatus(status, this::productLabel);
  }

  private String riskUnavailableReasonText(Optional<StockRiskReasonCodeV1> reason) {
    return PlayerFacingCopyV1.riskUnavailableReason(
        reason == null ? null : reason.orElse(null), this::productLabel);
  }

  private String availabilityText(InstrumentAvailability availability) {
    return PlayerFacingCopyV1.availability(availability, this::productLabel);
  }

  private String walletModeText(WalletShortTransactionModeV1 mode) {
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

  private List<OrderReadViewV1> filteredOrders(CommittedSnapshotV1 snapshot) {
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

  private void ensureSelectedOrder(CommittedSnapshotV1 snapshot, List<OrderReadViewV1> filtered) {
    if (selectedOrderId != null) {
      for (OrderReadViewV1 view : filtered) {
        if (selectedOrderId.equals(view.order().orderId())) {
          return;
        }
      }
    }
    selectedOrderId = filtered.isEmpty() ? null : filtered.get(0).order().orderId();
  }

  private Optional<OrderReadViewV1> selectedOrder(CommittedSnapshotV1 snapshot) {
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

  private String orderFilterText() {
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

  private String orderReasonText(OrderReasonCode reason) {
    return PlayerFacingCopyV1.orderReason(reason, this::productLabel);
  }

  private String orderStatusText(OrderStatus status) {
    return PlayerFacingCopyV1.orderStatus(status, this::productLabel);
  }

  private String walletOutcomeText(WalletSagaOutcome outcome) {
    return PlayerFacingCopyV1.walletOutcome(outcome, this::productLabel);
  }

  private String settlementStatusText(TerminationSettlementStatusV1 status) {
    return PlayerFacingCopyV1.settlementStatus(status, this::productLabel);
  }

  private String settlementReasonText(TerminationSettlementReasonCodeV1 reason) {
    return PlayerFacingCopyV1.settlementReason(reason, this::productLabel);
  }

  private String persistenceSaveEventText(PersistenceSaveEventV1 event) {
    return PlayerFacingCopyV1.persistenceSaveEvent(event, this::productLabel);
  }

  private String companyStructureText(CompanyAggregationKindV1 kind) {
    return kind == CompanyAggregationKindV1.INDEPENDENT_MARKET_COMPANY
        ? label("sxb.ui.company.structure.independent", "INDEPENDENT")
        : label("sxb.ui.company.structure.consortium", "SECTOR CONSORTIUM");
  }

  private String companyLifecycleText(InstrumentLifecycle lifecycle) {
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

  private String signedMoney(long minorUnits) {
    if (minorUnits == Long.MIN_VALUE) {
      return "-";
    }
    return (minorUnits > 0L ? "+" : "") + money(minorUnits);
  }

  private String optionalMoney(OptionalLong minorUnits) {
    return minorUnits.isPresent() ? money(minorUnits.getAsLong()) : "-";
  }

  private String optionalSignedMoney(OptionalLong minorUnits) {
    return minorUnits.isPresent() ? signedMoney(minorUnits.getAsLong()) : "-";
  }

  private static Optional<FillStagedCommitMarketStateV1> marketForInstrument(
      CommittedSnapshotV1 snapshot, String instrumentId) {
    FillStagedCommitMarketStateV1 market = snapshot.markets().get(instrumentId);
    return market == null ? Optional.<FillStagedCommitMarketStateV1>empty() : Optional.of(market);
  }

  private String money(long minorUnits) {
    return creditAmountFormatter.compactCredits(minorUnits);
  }

  private void renderRisk(TextPanelAPI text, CommittedSnapshotV1 snapshot) {
    Optional<RiskAccountProjectionReadViewV1> projectionOptional = riskAccountProjection(snapshot);
    if (!projectionOptional.isPresent()) {
      text.addPara(
          label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + label("sxb.ui.risk.unavailable", "Risk projection unavailable"),
          Color.ORANGE);
      return;
    }
    RiskAccountProjectionReadViewV1 projection = projectionOptional.get();
    if (!projection.riskSnapshot().isPresent()) {
      text.addPara(
          label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + riskUnavailableReasonText(projection.unavailableReason()),
          Color.ORANGE);
    } else {
      StockRiskSnapshotV1 risk = projection.riskSnapshot().get();
      text.addPara(
          label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + riskStatusText(risk.status())
              + " | "
              + label("sxb.ui.runtime.margin_ratio", "Margin ratio")
              + ": "
              + marginRatioText(risk)
              + " | "
              + label("sxb.ui.risk.margin_equity", "Margin equity")
              + ": "
              + money(risk.marginEquity().minorUnits())
              + " | "
              + label("sxb.ui.runtime.available_margin", "Available margin")
              + ": "
              + money(risk.availableMargin().minorUnits()),
          riskColor(risk.status()));
      text.addPara(
          label("sxb.ui.risk.gross_exposure", "Gross exposure")
              + ": "
              + money(risk.grossExposure().minorUnits())
              + " | "
              + label("sxb.ui.risk.initial_margin", "Initial margin")
              + ": "
              + money(risk.initialMargin().minorUnits())
              + " | "
              + label("sxb.ui.risk.maintenance_margin", "Maintenance margin")
              + ": "
              + money(risk.maintenanceMargin().minorUnits()),
          Color.LIGHT_GRAY);
    }
    if (projection.borrowDataUnavailable()) {
      text.addPara(
          label("sxb.ui.risk.borrow_unavailable", "Borrow data could not be read."), Color.ORANGE);
    } else if (selectedInstrumentId == null) {
      text.addPara(
          label(
              "sxb.ui.risk.select_instrument",
              "Select an instrument to inspect its borrow market."),
          Color.LIGHT_GRAY);
    } else if (projection.borrowPools().isEmpty()) {
      text.addPara(
          label("sxb.ui.risk.borrow_empty", "No borrow pool for the selected instrument."),
          Color.LIGHT_GRAY);
    } else {
      text.addPara(
          label("sxb.ui.risk.borrow", "Borrow")
              + ": "
              + label("sxb.ui.risk.recalled", "Recalled")
              + " "
              + projection.recalledContractCount()
              + " | "
              + label("sxb.ui.risk.buy_in", "Buy-in")
              + " "
              + projection.buyInRequiredContractCount(),
          projection.buyInRequiredContractCount() > 0L ? Color.ORANGE : Color.LIGHT_GRAY);
      text.addPara(
          label("sxb.ui.risk.contracts", "Visible contracts")
              + ": "
              + projection.borrowContracts().size(),
          Color.LIGHT_GRAY);
    }
    text.addPara(
        label("sxb.ui.risk.active_orders", "Active risk orders")
            + ": "
            + projection.activeRiskOrderCount(),
        Color.LIGHT_GRAY);
  }

  private static Color riskColor(StockRiskStatusV1 status) {
    UiTheme.Colors colors = UiTheme.defaults().colors();
    switch (status) {
      case NO_EXPOSURE:
        return new Color(colors.mutedText(), true);
      case HEALTHY:
        return new Color(colors.success(), true);
      case WARNING:
      case MARGIN_CALL:
        return new Color(colors.warning(), true);
      case LIQUIDATION_REQUIRED:
        return new Color(colors.critical(), true);
      default:
        throw new AssertionError("unreachable stock-risk status");
    }
  }

  private String marginRatioText(StockRiskSnapshotV1 risk) {
    return risk.marginRatioPpm().isPresent()
        ? BigDecimal.valueOf(risk.marginRatioPpm().getAsLong(), 4)
                .stripTrailingZeros()
                .toPlainString()
            + "%"
        : "-";
  }

  private static String percent(RateBps rate) {
    return BigDecimal.valueOf(rate.minorUnits(), 6).stripTrailingZeros().toPlainString();
  }

  private static String priceText(Price price) {
    return rawPriceText(price.raw());
  }

  private static String rawPriceText(long raw) {
    BigDecimal value = BigDecimal.valueOf(raw, Money.DECIMAL_SCALE).stripTrailingZeros();
    return (value.scale() < 2 ? value.setScale(2) : value).toPlainString();
  }

  private static String priceDeltaText(long delta) {
    BigDecimal value = BigDecimal.valueOf(delta, Money.DECIMAL_SCALE).abs().stripTrailingZeros();
    return (value.scale() < 2 ? value.setScale(2) : value).toPlainString();
  }

  private static String bidAskSpreadText(FillStagedCommitMarketStateV1 market) {
    try {
      long spread =
          Math.subtractExact(market.snapshot().ask().raw(), market.snapshot().bid().raw());
      return spread < 0L ? "-" : rawPriceText(spread);
    } catch (ArithmeticException overflow) {
      return "-";
    }
  }

  private static String priceChangePercent(Price previous, Price current) {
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

  private static String optionalVolumeValue(OptionalLong value) {
    return value != null && value.isPresent()
        ? String.format(Locale.ROOT, "%,d", value.getAsLong())
        : "-";
  }

  private static String signedReturnPercent(long realizedPnlMinorUnits, long costMinorUnits) {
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

  private void renderActiveOrders(TextPanelAPI text, List<OrderReadViewV1> activeOrders) {
    if (activeOrders.isEmpty()) {
      return;
    }
    text.addPara(label("sxb.ui.orders.section", "Working orders"), Color.CYAN);
    for (OrderReadViewV1 view : limited(activeOrders, displaySettings.visibleOrderLimit())) {
      long filled =
          Math.subtractExact(
              view.order().requestedQuantity().units(), view.order().remainingQuantity().units());
      StringBuilder line =
          new StringBuilder("  ")
              .append(sideText(view.order().side()))
              .append(" ")
              .append(orderTypeText(view.order().orderType()))
              .append("  ")
              .append(instrumentDisplayName(view.order().instrumentId()))
              .append("  ")
              .append(label("sxb.ui.orders.filled", "已成交"))
              .append(" ")
              .append(filled)
              .append(" / ")
              .append(view.order().requestedQuantity().units());
      view.order()
          .limitPrice()
          .ifPresent(
              price ->
                  line.append(" | ")
                      .append(label("sxb.ui.orders.limit", "Limit"))
                      .append(" ")
                      .append(money(price.raw())));
      view.order()
          .triggerPrice()
          .ifPresent(
              price ->
                  line.append(" | ")
                      .append(label("sxb.ui.orders.trigger", "Trigger"))
                      .append(" ")
                      .append(money(price.raw())));
      line.append(" | ").append(orderStatusText(view.order().status()));
      text.addPara(line.toString());
    }
  }

  private void renderRecentFills(
      TextPanelAPI text, List<CashTradingAccountReadViewV1.FillV1> fills) {
    if (fills.isEmpty()) {
      return;
    }
    text.addPara(label("sxb.ui.orders.fills", "Recent fills"), Color.CYAN);
    for (CashTradingAccountReadViewV1.FillV1 fill :
        limited(fills, displaySettings.visibleFillLimit())) {
      text.addPara(
          "  "
              + sideText(fill.side())
              + " "
              + instrumentDisplayName(fill.instrumentId())
              + " "
              + fill.quantity().units()
              + " @ "
              + money(fill.fillPrice().raw())
              + " | "
              + label("sxb.ui.orders.fee", "Fee")
              + " "
              + optionalMoney(fill.feeMinorUnits())
              + " | "
              + label("sxb.ui.orders.realized_pnl", "Realized P&L")
              + " "
              + optionalSignedMoney(fill.realizedPnlMinorUnits())
              + " | "
              + label("sxb.ui.orders.fill_tick", "Tick")
              + " "
              + fill.transactionTick());
    }
  }

  private void renderFeedback(TextPanelAPI text) {
    if (feedback == null || feedback.isEmpty()) {
      return;
    }
    text.addPara(feedback, feedbackError ? Color.ORANGE : Color.GREEN);
  }

  private void openNativeQuantityEditor() {
    openNumericInput(NumericInputTarget.QUANTITY);
  }

  private void openNativePriceEditor() {
    if (ticketMode == TicketMode.MARKET) {
      return;
    }
    openNumericInput(NumericInputTarget.PRICE);
  }

  private void openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType ticketType) {
    if (routeLegacyStockDialogToNativeTicket(ticketType, false)) {
      return;
    }
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            240f,
            label("sxb.ui.input.quantity_title", "Order quantity"),
            label("sxb.ui.input.quantity_prompt", "Enter a whole number of units."),
            Long.toString(tradingSettings.primaryOrderQuantity()),
            label("sxb.ui.command.submit", "Confirm"),
            label("sxb.ui.command.cancel", "Cancel"),
            label(
                "sxb.ui.input.invalid",
                "The value is invalid. Check the amount, quantity, and decimal places."),
            value -> submitTicket(ticketType, PLAYER_NUMERIC_INPUT.parseQuantity(value)));
    input.setOnDismissed(this::restoreWorkstationAfterInput);
    dialog.showCustomVisualDialog(460f, 280f, input);
  }

  private void openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType ticketType) {
    if (routeLegacyStockDialogToNativeTicket(ticketType, true)) {
      return;
    }
    Optional<CommittedSnapshotV1> current = runtimeSnapshot;
    if (!current.isPresent() || !selectedMarket(current.get()).isPresent()) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      render();
      return;
    }
    FillStagedCommitMarketStateV1 market = selectedMarket(current.get()).get();
    String initialPrice =
        priceText(
            ticketType == CashOrderTicketFactoryV1.TicketType.LIMIT_SELL
                ? market.snapshot().ask()
                : market.snapshot().bid());
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            300f,
            label("sxb.ui.input.order_ticket_title", "Custom order ticket"),
            label("sxb.ui.input.quantity_prompt", "Enter a whole number of units."),
            Long.toString(tradingSettings.primaryOrderQuantity()),
            label("sxb.ui.input.price_prompt", "Enter a price with up to four decimal places."),
            initialPrice,
            label("sxb.ui.command.submit", "Confirm"),
            label("sxb.ui.command.cancel", "Cancel"),
            label(
                "sxb.ui.input.invalid",
                "The value is invalid. Check the amount, quantity, and decimal places."),
            (quantityText, priceText) ->
                submitCustomTicket(
                    ticketType,
                    PLAYER_NUMERIC_INPUT.parseQuantity(quantityText),
                    PLAYER_NUMERIC_INPUT.parsePrice(priceText)));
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
  private boolean routeLegacyStockDialogToNativeTicket(
      CashOrderTicketFactoryV1.TicketType ticketType, boolean priceTarget) {
    if (!nativeWorkstation) {
      return false;
    }
    switch (ticketType) {
      case MARKET_BUY:
        ticketSide = TicketSide.BUY;
        ticketMode = TicketMode.MARKET;
        ticketFinancing = TicketFinancing.CASH;
        break;
      case MARKET_SELL:
        ticketSide = TicketSide.SELL;
        ticketMode = TicketMode.MARKET;
        ticketFinancing = TicketFinancing.CASH;
        break;
      case LIMIT_BUY:
        ticketSide = TicketSide.BUY;
        ticketMode = TicketMode.LIMIT;
        ticketFinancing = TicketFinancing.CASH;
        break;
      case LIMIT_SELL:
        ticketSide = TicketSide.SELL;
        ticketMode = TicketMode.LIMIT;
        ticketFinancing = TicketFinancing.CASH;
        break;
      case STOP_SELL:
        ticketSide = TicketSide.SELL;
        ticketMode = TicketMode.STOP;
        ticketFinancing = TicketFinancing.CASH;
        break;
      case OPEN_SHORT_MARKET:
        ticketSide = TicketSide.SELL;
        ticketMode = TicketMode.MARKET;
        ticketFinancing = TicketFinancing.SHORT_OPEN;
        break;
      case OPEN_SHORT_LIMIT:
        ticketSide = TicketSide.SELL;
        ticketMode = TicketMode.LIMIT;
        ticketFinancing = TicketFinancing.SHORT_OPEN;
        break;
      case CLOSE_SHORT_MARKET:
        ticketSide = TicketSide.BUY;
        ticketMode = TicketMode.MARKET;
        ticketFinancing = TicketFinancing.SHORT_CLOSE;
        break;
      case CLOSE_SHORT_LIMIT:
        ticketSide = TicketSide.BUY;
        ticketMode = TicketMode.LIMIT;
        ticketFinancing = TicketFinancing.SHORT_CLOSE;
        break;
      default:
        throw new AssertionError("unreachable ticket type");
    }
    navigation = navigation.select(WorkspaceId.INSTRUMENT);
    workstationInspectorOpen = true;
    if (priceTarget && ticketMode != TicketMode.MARKET) {
      Optional<CommittedSnapshotV1> current = runtimeSnapshot;
      Optional<FillStagedCommitMarketStateV1> market =
          current.isPresent() ? selectedMarket(current.get()) : Optional.empty();
      if (!market.isPresent()) {
        setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
        render();
        return true;
      }
      orderPriceDraft = priceText(defaultConditionalPrice(market.get()));
      workstationRebuildPending = true;
      openNumericInput(NumericInputTarget.PRICE);
      return true;
    }
    workstationRebuildPending = true;
    openNumericInput(NumericInputTarget.QUANTITY);
    return true;
  }

  private void openCustomCreditsDialog(boolean deposit) {
    if (nativeWorkstation) {
      openNumericInput(
          deposit ? NumericInputTarget.CREDITS_DEPOSIT : NumericInputTarget.CREDITS_WITHDRAW);
      return;
    }
    long defaultAmount =
        deposit
            ? tradingSettings.walletDepositCredits()
            : tradingSettings.walletWithdrawalCredits();
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            240f,
            label("sxb.ui.input.credits_title", "Credit amount"),
            label("sxb.ui.input.credits_prompt", "Enter a whole number of credits."),
            Long.toString(defaultAmount),
            label("sxb.ui.command.submit", "Confirm"),
            label("sxb.ui.command.cancel", "Cancel"),
            label(
                "sxb.ui.input.invalid",
                "The value is invalid. Check the amount, quantity, and decimal places."),
            value -> {
              long credits = PLAYER_NUMERIC_INPUT.parseCredits(value);
              if (deposit) {
                depositCredits(credits);
              } else {
                withdrawCredits(credits);
              }
            });
    input.setOnDismissed(this::restoreWorkstationAfterInput);
    dialog.showCustomVisualDialog(460f, 280f, input);
  }

  private void restoreWorkstationAfterInput() {
    if (!nativeWorkstation || dialog == null) {
      return;
    }
    try {
      // 输入 Modal 关闭后恢复主 VisualPanel，再复用原 CustomPanel 树。
      dialog.showVisualPanel();
      rebuildWorkstation();
      render();
    } catch (RuntimeException | LinkageError failure) {
      logUiWarning("native workstation restore failed; using text fallback", failure);
      deactivateWorkstationToTextFallback();
      render();
    }
  }

  private void submitCurrentTicket() {
    long quantity;
    try {
      quantity = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
    } catch (IllegalArgumentException failure) {
      setFeedback(
          label(
              "sxb.ui.input.invalid_quantity",
              "Enter a positive whole-number quantity within the supported range."),
          true);
      render();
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
      render();
      return;
    }
    submitCustomTicket(currentTicketType(), quantity, conditionalPrice, ticketFinancing);
  }

  private CashOrderTicketFactoryV1.TicketType currentTicketType() {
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

  private String ticketSubmitText(boolean hasActiveBatch) {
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
  private long activeLotSize() {
    if (!runtimeSnapshot.isPresent()) {
      return 1L;
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(runtimeSnapshot.get());
    return market.isPresent() ? market.get().snapshot().lotSizeUnits().units() : 1L;
  }

  /** 保证买入草稿使用整手，卖出允许任意正整数股。 */
  private void ensureTicketQuantityLot(FillStagedCommitMarketStateV1 market) {
    long lotSize = Math.max(1L, market.snapshot().lotSizeUnits().units());
    try {
      long quantity = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
      if (quantitySatisfiesTicketGrid(quantity)) {
        long clamped = clampTicketQuantityToAffordable(quantity);
        if (clamped != quantity) {
          orderQuantityDraft = Long.toString(clamped);
        }
        return;
      }
    } catch (IllegalArgumentException ignored) {
      // 空草稿或非法数量回退到当前方向允许的最小有效整手数量。
    }
    orderQuantityDraft =
        Long.toString(
            OrderQuantityRulesV1.minimumQuantity(
                ticketSide == TicketSide.BUY ? OrderSide.BUY : OrderSide.SELL, lotSize));
  }

  /** 在创建预览或提交命令前校验方向相关的数量规则。 */
  private boolean validateTicketQuantity(long quantity) {
    if (quantitySatisfiesTicketGrid(quantity)) {
      return true;
    }
    setFeedback(quantityInputErrorMessage(), true);
    render();
    return false;
  }

  private boolean quantitySatisfiesTicketGrid(long quantity) {
    return OrderQuantityRulesV1.isValidQuantity(
        ticketSide == TicketSide.BUY ? OrderSide.BUY : OrderSide.SELL,
        quantity,
        Math.max(1L, activeLotSize()));
  }

  private String quantityInputErrorMessage() {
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
  private long normalizeQuickQuantity(long configuredQuantity) {
    long lotSize = Math.max(1L, activeLotSize());
    return OrderQuantityRulesV1.normalizeRequestedQuantity(
        ticketSide == TicketSide.BUY ? OrderSide.BUY : OrderSide.SELL, configuredQuantity, lotSize);
  }

  private void adjustTicketQuantity(long delta) {
    long current;
    try {
      current = PLAYER_NUMERIC_INPUT.parseQuantity(orderQuantityDraft);
    } catch (IllegalArgumentException failure) {
      current = tradingSettings.primaryOrderQuantity();
    }
    long lotSize = Math.max(1L, activeLotSize());
    long step =
        OrderQuantityRulesV1.quantityStep(
            ticketSide == TicketSide.BUY ? OrderSide.BUY : OrderSide.SELL, lotSize);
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

  private void adjustConditionalPrice(long steps) {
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
  private void commitInlineQuantity(String value, String fallback) {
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
    renderLocal();
  }

  /** 提交内联条件价输入；数值规范化后重新生成票据摘要。 */
  private void commitInlinePrice(String value, String fallback) {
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
    renderLocal();
  }

  /** Esc 取消内联编辑时恢复进入编辑前的副本，不产生任何业务提交。 */
  private void cancelInlineDraft(Runnable restore) {
    Objects.requireNonNull(restore, "restore").run();
    feedback = null;
    feedbackError = false;
    renderLocal();
  }

  /** 将条件价直接对齐到同一 committed 市场的 clean mark，不接受 UI 生成的替代价格。 */
  private void fillConditionalPriceToCurrentMark() {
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

  private void refreshCompanyCatalogMigrationPreview() {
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

  private void openCompanyCatalogMigrationModal() {
    numericInputTarget = null;
    numericInputDraft = "";
    numericInputError = null;
    exitPlanModalOpen = false;
    exitPlanError = null;
    refreshCompanyCatalogMigrationPreview();
    companyCatalogMigrationResult = null;
    companyCatalogMigrationModalOpen = true;
    renderLocal();
  }

  private void refreshCompanyCatalogMigrationFromModal() {
    refreshCompanyCatalogMigrationPreview();
    companyCatalogMigrationResult = null;
    renderLocal();
  }

  private void closeCompanyCatalogMigrationModal() {
    if (!companyCatalogMigrationModalOpen) {
      return;
    }
    companyCatalogMigrationModalOpen = false;
    companyCatalogMigrationResult = null;
    renderLocal();
  }

  private void confirmCompanyCatalogMigration() {
    CompanyCatalogMigrationUiPort.PreviewV1 preview = companyCatalogMigrationPreview;
    if (preview == null
        || preview.state() != CompanyCatalogMigrationUiPort.StateV1.READY
        || preview.confirmationToken().isEmpty()) {
      companyCatalogMigrationResult =
          new CompanyCatalogMigrationUiPort.ResultV1(
              false, false, CompanyCatalogMigrationUiPort.FailureV1.NOT_PENDING, 0, 0);
      renderLocal();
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
    render();
  }

  private void openExitPlanModal() {
    OptionalLong sellable = sellableQuantity(runtimeSnapshot);
    if (!sellable.isPresent() || sellable.getAsLong() <= 0L) {
      setFeedback(label("sxb.ui.position.exit_plan_requires_long", "该退出计划入口当前只适用于已有可卖多头仓位。"), true);
      renderLocal();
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
    renderLocal();
  }

  private void closeExitPlanModal() {
    if (!exitPlanModalOpen) {
      return;
    }
    exitPlanModalOpen = false;
    exitPlanError = null;
    renderLocal();
  }

  private String defaultExitPlanPriceText() {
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
  private void commitExitPlanInlineDraft(boolean percentBasis, String value, String fallback) {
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
    renderLocal();
  }

  private void setExitPlanPercentBps(int bps) {
    if (bps <= 0) {
      throw new IllegalArgumentException("exit-plan percent must be positive");
    }
    exitPlanPercentDraft =
        java.math.BigDecimal.valueOf(bps, 2).stripTrailingZeros().toPlainString();
    exitPlanPriceDraft = exitPlanPriceFromPercent(bps);
    exitPlanError = null;
  }

  private String exitPlanPriceFromPercent(int bps) {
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
  private java.math.BigDecimal selectedEffectiveLeverage() {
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

  private OptionalLong selectedAverageEntryRaw() {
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

  private Optional<Price> selectedEstimatedLiquidationPrice() {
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

  private String exitPlanPriceFromDistance(int distanceBps) {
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

  private OptionalLong selectedCleanMarkRaw() {
    if (!runtimeSnapshot.isPresent()) {
      return OptionalLong.empty();
    }
    Optional<FillStagedCommitMarketStateV1> market = selectedMarket(runtimeSnapshot.get());
    return market.isPresent()
        ? OptionalLong.of(market.get().snapshot().cleanMark().raw())
        : OptionalLong.empty();
  }

  private void submitExitPlan() {
    Optional<CommittedOrderContext> context = committedOrderContext();
    OptionalLong sellable = sellableQuantity(runtimeSnapshot);
    OptionalLong mark = selectedCleanMarkRaw();
    if (!context.isPresent() || !sellable.isPresent() || !mark.isPresent()) {
      exitPlanError = label("sxb.ui.exit_plan.unavailable", "当前没有可验证的持仓或已提交行情。");
      renderLocal();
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
      renderLocal();
      return;
    }
    if (exitPlanMode == ExitPlanMode.TAKE_PROFIT && trigger.raw() <= mark.getAsLong()) {
      exitPlanError = label("sxb.ui.exit_plan.tp_order", "止盈触发价必须高于当前标记价。");
      renderLocal();
      return;
    }
    if (exitPlanMode == ExitPlanMode.STOP_LOSS && trigger.raw() >= mark.getAsLong()) {
      exitPlanError = label("sxb.ui.exit_plan.sl_order", "止损触发价必须低于当前标记价。");
      renderLocal();
      return;
    }
    Optional<Price> liquidation = selectedEstimatedLiquidationPrice();
    if (exitPlanMode != ExitPlanMode.TAKE_PROFIT
        && liquidation.isPresent()
        && trigger.raw() <= liquidation.get().raw()) {
      exitPlanError =
          label("sxb.ui.exit_plan.sl_below_liquidation", "止损触发价必须高于估算强平价；当前杠杆会把该比例放大到强平线以下。");
      renderLocal();
      return;
    }
    long quantity = closeQuantity(sellable.getAsLong(), exitPlanQuantityPercentage, 1L);
    if (quantity <= 0L) {
      exitPlanError = label("sxb.ui.exit_plan.no_quantity", "退出计划数量必须大于零。");
      renderLocal();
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

  private void preparePositionCloseDraft(int percentage) {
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
        renderLocal();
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
        renderLocal();
        return;
      }
      orderQuantityDraft = Long.toString(quantity);
    } else {
      setFeedback(
          label("sxb.ui.position.no_close_quantity", "No position is available to close."), true);
      renderLocal();
      return;
    }
    ticketMode = TicketMode.MARKET;
    ticketCloseMode = true;
    orderPriceDraft = "";
    ticketMarginPreview = null;
    ticketMarginPreviewKey = null;
    renderLocal();
  }

  private static long closeQuantity(long totalUnits, int percentage, long step) {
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

  private void fillTicketQuantityToPosition() {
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
  private long maximumAffordableCashBuyQuantity(
      CommittedSnapshotV1 current, FillStagedCommitMarketStateV1 market) {
    if (ticketSide != TicketSide.BUY || ticketFinancing != TicketFinancing.CASH) {
      return 0L;
    }
    Price price;
    try {
      price =
          ticketMode == TicketMode.MARKET
              ? market.snapshot().ask()
              : PLAYER_NUMERIC_INPUT.parsePrice(orderPriceDraft);
    } catch (IllegalArgumentException failure) {
      return 0L;
    }
    long lotSize = Math.max(1L, activeLotSize());
    long spendableCash = ticketSpendableCashMinorUnits(current);
    long high =
        Math.min(TerminalTradingSettingsV1.MAX_ORDER_QUANTITY, spendableCash / price.raw())
            / lotSize
            * lotSize;
    long low = 0L;
    while (low < high) {
      long middle = low + (high - low + 1L) / 2L;
      middle = middle / lotSize * lotSize;
      if (middle <= low) {
        middle = Math.min(high, low + lotSize);
      }
      Optional<CashBuyReservationEstimatorV1.EstimateV1> estimate =
          cashReservationEstimate(market, middle);
      if (estimate.isPresent() && estimate.get().total().minorUnits() <= spendableCash) {
        low = middle;
      } else {
        high = Math.max(0L, middle - lotSize);
      }
    }
    return low / lotSize * lotSize;
  }

  private long clampTicketQuantityToAffordable(long quantity) {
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

  private Price defaultConditionalPrice(FillStagedCommitMarketStateV1 market) {
    if (ticketMode == TicketMode.LIMIT && ticketSide == TicketSide.SELL) {
      return market.snapshot().ask();
    }
    return market.snapshot().bid();
  }

  private String estimatedTicketValue(FillStagedCommitMarketStateV1 market) {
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
  private String ticketAvailableMarginText(CommittedSnapshotV1 current) {
    return current
        .riskResult()
        .flatMap(result -> result.snapshot())
        .map(risk -> money(risk.availableMargin().minorUnits()))
        .orElse("-");
  }

  /** 现金提单最多只能动用未被保证金质押的部分，避免同一笔现金重复使用。 */
  private long ticketSpendableCashMinorUnits(CommittedSnapshotV1 current) {
    long cashFree = current.account().cashFree().minorUnits();
    if (!current.riskResult().isPresent() || !current.riskResult().get().snapshot().isPresent()) {
      return 0L;
    }
    long available = current.riskResult().get().snapshot().get().availableMargin().minorUnits();
    return available <= 0L ? 0L : Math.min(Math.max(0L, cashFree), available);
  }

  private String ticketSpendableCashText(CommittedSnapshotV1 current) {
    return money(ticketSpendableCashMinorUnits(current));
  }

  private Optional<CashBuyReservationEstimatorV1.EstimateV1> cashReservationEstimate(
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
      return Optional.of(
          CashBuyReservationEstimatorV1.estimate(
              basePrice,
              Quantity.ofUnits(quantity),
              market.snapshot().baseVolumeAtOpen().units(),
              market.impactState().inventoryPressureBps(),
              cashReservationPolicy,
              market.snapshot().temporaryImpactCapBps()));
    } catch (RuntimeException | LinkageError failure) {
      return Optional.empty();
    }
  }

  private String ticketPositionLine(CommittedSnapshotV1 snapshot, String instrumentId) {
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

  private void submitTicket(CashOrderTicketFactoryV1.TicketType ticketType, long quantity) {
    submitTicket(ticketType, quantity, TicketFinancing.CASH);
  }

  private void submitTicket(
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

  private void submitCustomTicket(
      CashOrderTicketFactoryV1.TicketType ticketType, long quantity, Price conditionalPrice) {
    submitCustomTicket(ticketType, quantity, conditionalPrice, TicketFinancing.CASH);
  }

  private void submitCustomTicket(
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
  private boolean rejectDuplicateAutoBatch(boolean autoBatch, String instrumentId) {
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
    render();
    return true;
  }

  private Optional<CommittedOrderContext> committedOrderContext() {
    if (!synchronizeRuntimeClockForCommand()) {
      setClockAlignmentFeedback();
      return Optional.empty();
    }
    Optional<CommittedSnapshotV1> current = runtimeSnapshot;
    if (!current.isPresent()) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      render();
      return Optional.empty();
    }
    Optional<FillStagedCommitMarketStateV1> selected = selectedMarket(current.get());
    if (!selected.isPresent()) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      render();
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

  private void submitCommand(
      OrderSubmissionCommandV1 command, String suffix, TicketFinancing financing) {
    if (!allowsEquityOrderActions()) {
      setFeedback(
          productLabel(
              "sxb.ui.commodity.order_blocked",
              "Equity orders cannot be submitted while the commodity view is active.",
              "商品视图激活时不能提交股票订单。"),
          true);
      render();
      return;
    }
    if (financing == TicketFinancing.SHORT_OPEN && !tradingSettings.shortSellingEnabled()) {
      setFeedback(
          label("sxb.ui.ticket.short_disabled", "Short selling is disabled in the mod settings."),
          true);
      render();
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
        render();
        return;
      }
      if (!shortPreview.get().canOpen()) {
        setFeedback(
            label(
                "sxb.ui.order.short_preview_rejected",
                "Short selling is unavailable now. Check borrow availability, margin, and price limits."),
            true);
        render();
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
      render();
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
      render();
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
  private void submitAcceptedCommand(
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
      render();
      return;
    }
    logUiSummary(
        "orderSubmit="
            + result.get().status().name()
            + " reason="
            + result.get().reasonCode().map(Enum::name).orElse("none"));
    setFeedback(resultText(result.get()), isError(result.get()));
    render();
  }

  private void submitSellAll(CashOrderTicketFactoryV1.TicketType ticketType) {
    OptionalLong quantity = sellableQuantity(runtimeSnapshot);
    if (!quantity.isPresent()) {
      setFeedback(
          label("sxb.ui.order.no_sellable_position", "No sellable position is available."), true);
      render();
      return;
    }
    submitTicket(ticketType, quantity.getAsLong());
  }

  /**
   * 玩家提交订单前把市场推进到当前战役日。
   *
   * <p>日频市场不再由盘中开闭市状态阻塞交易；只读时钟仍必须和游戏日历对齐，避免使用前一日的 tick 和报价构造命令。
   */
  private boolean synchronizeRuntimeClockForCommand() {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      runtimeSnapshot = renderRuntimeSession(null);
      return false;
    }
    boolean aligned =
        runtimeProvider.alignMarketClockForCommand(
            StarsectorCampaignTime.normalizeTimestamp(
                Global.getSector().getClock().getTimestamp()));
    runtimeSnapshot = renderRuntimeSession(null);
    return aligned;
  }

  private void setClockAlignmentFeedback() {
    setFeedback(
        label(
            "sxb.ui.order.clock_not_aligned",
            "The market time is still catching up. Please try again in a moment."),
        true);
    render();
  }

  private OptionalLong sellableQuantity(Optional<CommittedSnapshotV1> current) {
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
  private OptionalLong shortUnits(CommittedSnapshotV1 snapshot, String instrumentId) {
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

  private void settleNpcTermination() {
    if (!synchronizeRuntimeClockForCommand()) {
      setClockAlignmentFeedback();
      return;
    }
    Optional<CommittedSnapshotV1> current = runtimeSnapshot;
    if (!current.isPresent() || !selectedMarket(current.get()).isPresent()) {
      setFeedback(label("sxb.ui.order.no_market", "No committed market is available."), true);
      render();
      return;
    }
    if (!terminationSettlementReady(current.get())) {
      setFeedback(
          label(
              "sxb.ui.company.settlement_not_ready",
              "Termination settlement prerequisites are no longer satisfied."),
          true);
      render();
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
      render();
      return;
    }
    setFeedback(terminationResultText(result.get()), terminationNeedsAttention(result.get()));
    render();
  }

  private String terminationResultText(TerminationSettlementResultV1 result) {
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

  private static boolean terminationNeedsAttention(TerminationSettlementResultV1 result) {
    return result.status() != TerminationSettlementStatusV1.APPLIED
        && result.status() != TerminationSettlementStatusV1.REPLAYED;
  }

  /** 从账户票据的内联输入读取正整数信用点并提交对应钱包业务。 */
  private void submitInlineWalletTransfer(boolean deposit) {
    String raw = deposit ? walletDepositDraft : walletWithdrawalDraft;
    long credits;
    try {
      credits = PLAYER_NUMERIC_INPUT.parseCredits(raw == null ? "" : raw.trim());
    } catch (IllegalArgumentException failure) {
      setFeedback(label("sxb.ui.input.credits_prompt", "Enter a whole number of credits."), true);
      renderLocal();
      return;
    }
    if (deposit) {
      depositCredits(credits);
    } else {
      withdrawCredits(credits);
    }
  }

  private void depositCredits(long credits) {
    WalletRecoverySnapshotV1 recovery = walletRecoverySnapshot();
    if (!recovery.normalWalletOperationsAllowed()) {
      setFeedback(walletRecoveryBlockedText(), true);
      render();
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
      render();
      return;
    }
    logUiSummary(
        "walletDeposit outcome="
            + result.get().outcome().name()
            + " diagnostic="
            + (result.get().diagnosticCode() == null ? "none" : result.get().diagnosticCode()));
    setFeedback(walletResultText(result.get()), walletNeedsAttention(result.get()));
    render();
  }

  private void withdrawCredits(long credits) {
    WalletRecoverySnapshotV1 recovery = walletRecoverySnapshot();
    if (!recovery.normalWalletOperationsAllowed()) {
      setFeedback(walletRecoveryBlockedText(), true);
      render();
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
      render();
      return;
    }
    logUiSummary(
        "walletWithdraw outcome="
            + result.get().outcome().name()
            + " diagnostic="
            + (result.get().diagnosticCode() == null ? "none" : result.get().diagnosticCode()));
    setFeedback(walletResultText(result.get()), walletNeedsAttention(result.get()));
    render();
  }

  private void cancelOrder(String orderId) {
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
      render();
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
      render();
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
      render();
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
    render();
  }

  /** 一键清理当前标的历史重复智能单，解除重复的整笔资金预占。 */
  private void cancelAutoBatchOrdersForSelectedInstrument() {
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
      render();
      return;
    }
    List<String> orderIds = new ArrayList<String>();
    for (OrderV2 order : activeAutoBatchOrders(runtimeSnapshot.get(), selectedInstrumentId)) {
      orderIds.add(order.orderId());
    }
    if (orderIds.isEmpty()) {
      setFeedback(label("sxb.ui.ticket.auto_batch_none", "该股票没有智能委托。"), true);
      render();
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
    render();
  }

  private WalletRecoverySnapshotV1 walletRecoverySnapshot() {
    try {
      return commandProvider.walletRecoverySnapshot();
    } catch (RuntimeException | LinkageError failure) {
      LOG.warn("[SXB][WALLET] Recovery status projection failed.", failure);
      return WalletRecoverySnapshotV1.unavailable("wallet-recovery-projection-failed");
    }
  }

  private String walletRecoveryBlockedText() {
    return label(
        "sxb.ui.wallet.operations_blocked",
        "Wallet operations are safety-locked. Save and fully reload the campaign before retrying.");
  }

  private String resultText(OrderResultV1 result) {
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

  private String walletResultText(WalletShortTransactionResultV1 result) {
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

  private static boolean isError(OrderResultV1 result) {
    return result.status() == OrderCommandStatusV1.REJECTED
        || result.status() == OrderCommandStatusV1.RECOVERY_REQUIRED;
  }

  private static boolean walletNeedsAttention(WalletShortTransactionResultV1 result) {
    return result.outcome() != WalletSagaOutcome.COMPLETED;
  }

  private void setFeedback(String message, boolean error) {
    feedback = message;
    feedbackError = error;
  }

  private String nextCommandSuffix(String action) {
    commandSequence++;
    // nanoTime 区分重开的对话框和进程内回调，commandSequence 区分同一时钟值内的命令；这些 ID 只标识尝试，经济幂等仍由内核命令字段和日志保证。
    return action
        + "-"
        + Long.toUnsignedString(System.nanoTime())
        + "-"
        + Long.toUnsignedString(commandSequence);
  }

  private static String shortId(String value) {
    // 此值仅用于展示，绝不能作为命令身份。
    return value.substring(0, Math.min(10, value.length()));
  }

  private void renderPersistenceStatus(TextPanelAPI text) {
    PersistenceStatusSummaryV1 status = safePersistenceStatus();
    StringBuilder line = new StringBuilder();
    line.append(label("sxb.ui.status.save_state", "Save state"))
        .append(": ")
        .append(
            status.writeAllowed()
                ? label("sxb.ui.status.writable", "Writable")
                : label("sxb.ui.status.read_only", "Read-only"))
        .append(" | ")
        .append(label("sxb.ui.status.save_event", "Save event"))
        .append(": ")
        .append(persistenceSaveEventText(status.saveEvent()));
    boolean warning =
        !status.writePipelineEnabled() || status.saveEvent() == PersistenceSaveEventV1.SAVE_FAILED;
    text.addPara(line.toString(), warning ? Color.ORANGE : Color.LIGHT_GRAY);
  }

  private void renderSnapshot(TextPanelAPI text, GameEconomySnapshot value) {
    GameRuntimeIdentity identity = value.identity();
    text.addPara(
        label("sxb.ui.readonly.label.game", "Game")
            + ": "
            + identity.gameVersion()
            + "    "
            + label("sxb.ui.readonly.label.date", "Date")
            + ": "
            + identity.gameDate());
    text.addPara(
        label("sxb.ui.readonly.label.player", "Player")
            + ": "
            + identity.playerName()
            + "    "
            + label("sxb.ui.readonly.label.faction", "Faction")
            + ": "
            + identity.playerFaction()
            + "    "
            + label("sxb.ui.readonly.label.iron_mode", "Iron mode")
            + ": "
            + (identity.ironMode()
                ? label("sxb.ui.readonly.value.yes", "Yes")
                : label("sxb.ui.readonly.value.no", "No")));
    text.addPara(
        label("sxb.ui.readonly.label.seed", "Seed")
            + ": "
            + identity.campaignSeed()
            + "    "
            + label("sxb.ui.readonly.label.difficulty", "Difficulty")
            + ": "
            + identity.difficulty());
    text.addPara(
        label("sxb.ui.readonly.label.factions", "Factions")
            + ": "
            + value.factionCount()
            + "    "
            + label("sxb.ui.readonly.label.visible_markets", "Visible markets")
            + ": "
            + value.visibleMarketCount()
            + "    "
            + label("sxb.ui.readonly.label.hidden_markets", "Hidden markets")
            + ": "
            + value.hiddenMarketCount()
            + "    "
            + label("sxb.ui.readonly.label.condition_markets", "Condition-only markets")
            + ": "
            + value.conditionOnlyMarketCount()
            + "    "
            + label("sxb.ui.readonly.label.failed_reads", "Failed reads")
            + ": "
            + value.failedMarketCount());
    text.addPara(
        label("sxb.ui.readonly.label.industry_instances", "Industry instances")
            + ": "
            + value.industryInstanceCount()
            + "    "
            + label("sxb.ui.readonly.label.industry_types", "Industry types")
            + ": "
            + value.uniqueIndustryCount()
            + "    "
            + label("sxb.ui.readonly.label.economic_commodities", "Economic commodities")
            + ": "
            + value.economicCommodityCount());
    String classificationHash = value.classification().classificationHash();
    text.addPara(
        label("sxb.ui.readonly.label.semantic_classified", "Classified industries")
            + ": "
            + value.classification().classifiedCount()
            + "    "
            + label("sxb.ui.readonly.label.semantic_unclassified", "Unclassified industries")
            + ": "
            + value.classification().unclassifiedCount()
            + "    "
            + label("sxb.ui.readonly.label.semantic_conflicts", "Classification conflicts")
            + ": "
            + value.classification().conflictCount()
            + "    "
            + label("sxb.ui.readonly.label.classification_hash", "Classification hash")
            + ": "
            + classificationHash.substring(0, Math.min(12, classificationHash.length())));
    if (!value.sourceModIds().isEmpty()) {
      text.addPara(
          label("sxb.ui.readonly.label.detected_mods", "Detected source mods")
              + ": "
              + joinLimited(value.sourceModIds(), displaySettings.visibleIndustryLimit()));
    }
    if (!displaySettings.showEconomyPreview()) {
      return;
    }
    text.addPara(
        label("sxb.ui.readonly.label.market_preview", "Market preview")
            + " ("
            + Math.min(displaySettings.visibleMarketLimit(), value.markets().size())
            + "/"
            + value.markets().size()
            + "):");
    if (value.markets().isEmpty()) {
      text.addPara(
          label("sxb.ui.readonly.note.no_markets", "No visible economic markets are available."));
    } else {
      for (GameMarketObservation market :
          limited(value.markets(), displaySettings.visibleMarketLimit())) {
        text.addPara(formatMarket(market));
      }
    }
    if (!value.industryIds().isEmpty()) {
      text.addPara(
          label("sxb.ui.readonly.label.detected_industries", "Detected industry types")
              + ": "
              + joinLimited(value.industryIds(), displaySettings.visibleIndustryLimit())
              + "    "
              + label(
                  "sxb.ui.readonly.note.modded_retained",
                  "Modded and unknown identifiers are retained for compatibility."));
    }
  }

  private void configureOptions(Optional<CommittedSnapshotV1> current) {
    OptionPanelAPI options = dialog.getOptionPanel();
    options.clearOptions();
    if (current.isPresent()) {
      ensureSelectedMarket(current.get());
    }
    addWorkspaceOptions(options);
    addTestToolOptions(options);
    if (assetFilter == AssetFilter.FUTURES
        && (navigation.current() == WorkspaceId.MARKETS
            || navigation.current() == WorkspaceId.INSTRUMENT)) {
      addCommoditySelectionOptions(options);
      addCommodityActionOptions(options);
    }
    if (!isCommodityWorkspaceActive()
        && allowsEquityOrderActions()
        && current.isPresent()
        && (navigation.current() == WorkspaceId.MARKETS
            || navigation.current() == WorkspaceId.INSTRUMENT)) {
      addMarketSelectionOptions(options, current.get());
    }
    if (!isCommodityWorkspaceActive()
        && allowsEquityOrderActions()
        && current.isPresent()
        && navigation.current() == WorkspaceId.INSTRUMENT
        && selectedMarket(current.get()).isPresent()) {
      addTradeOptions(options, current);
    }
    if (current.isPresent() && navigation.current() == WorkspaceId.ACCOUNT) {
      WalletRecoverySnapshotV1 recoverySnapshot = walletRecoverySnapshot();
      if (recoverySnapshot.normalWalletOperationsAllowed()) {
        options.addOption(
            String.format(
                Locale.ROOT,
                label("sxb.ui.wallet.deposit_1000", "Deposit %s"),
                money(Money.ofCredits(tradingSettings.walletDepositCredits()).minorUnits())),
            OPTION_DEPOSIT_ONE_THOUSAND);
        options.addOption(
            String.format(
                Locale.ROOT,
                label("sxb.ui.wallet.withdraw_1000", "Withdraw %s"),
                money(Money.ofCredits(tradingSettings.walletWithdrawalCredits()).minorUnits())),
            OPTION_WITHDRAW_ONE_THOUSAND);
        options.addOption(
            label("sxb.ui.wallet.custom_deposit", "Custom deposit"), OPTION_CUSTOM_DEPOSIT);
        options.addOption(
            label("sxb.ui.wallet.custom_withdraw", "Custom withdrawal"), OPTION_CUSTOM_WITHDRAW);
      }
    }
    if (current.isPresent() && navigation.current() == WorkspaceId.ORDERS) {
      options.addOption(
          label(
              terminalOrderHistory ? "sxb.ui.orders.show_active" : "sxb.ui.orders.show_history",
              terminalOrderHistory ? "Show working orders" : "Show order history"),
          OPTION_ORDER_HISTORY_TOGGLE);
      if (!terminalOrderHistory) {
        addCancelOptions(options, current.get());
      }
    }
    if (current.isPresent()
        && navigation.current() == WorkspaceId.COMPANY_RESEARCH
        && terminationSettlementReady(current.get())) {
      options.addOption(
          label(
              "sxb.ui.company.settle_termination",
              "Settle delisted position at the certified reference price"),
          OPTION_SETTLE_TERMINATION);
    }
    if (navigation.current() == WorkspaceId.DIAGNOSTICS) {
      options.addOption(
          label("sxb.ui.command.export_diagnostics", "Export diagnostics"),
          OPTION_EXPORT_DIAGNOSTICS);
    }
    String refresh = localization.text(TerminalLocalization.KEY_REFRESH, "Refresh");
    String close = localization.text(TerminalLocalization.KEY_CLOSE, "Close");
    options.addOption(refresh, OPTION_REFRESH);
    options.addOption(close, OPTION_CLOSE);
    dialog.setOptionOnEscape(close, OPTION_CLOSE);
  }

  private void addWorkspaceOptions(OptionPanelAPI options) {
    for (WorkspaceId workspace :
        new WorkspaceId[] {
          WorkspaceId.INSTRUMENT,
          WorkspaceId.MARKETS,
          WorkspaceId.ORDERS,
          WorkspaceId.ACCOUNT,
          WorkspaceId.COMPANY_RESEARCH,
          WorkspaceId.DIAGNOSTICS
        }) {
      if (!displaySettings.canNavigateTo(workspace)) {
        continue;
      }
      String prefix = workspace == navigation.current() ? "> " : "";
      options.addOption(
          prefix + workspaceLabel(workspace), OPTION_WORKSPACE_PREFIX + workspace.id());
    }
  }

  private void addTestToolOptions(OptionPanelAPI options) {
    // 测试工具只出现在诊断工作区，保持正常交易页的紧凑布局；长期场景在对话框外持久化，并在此恢复。
    if (!testTools.enabled() || navigation.current() != WorkspaceId.DIAGNOSTICS) {
      return;
    }
    for (TerminalTestToolHost.Action action : testTools.actions()) {
      // SXB-RISK: 测试动作故意显示在生产终端选项旁，便于一次性存档快速铺量。修改由宿主执行，对话框本身不直接访问游戏对象。
      String actionLabel = label(action.labelKey(), action.fallbackLabel());
      Object[] formatArgs = action.formatArgs();
      if (formatArgs.length > 0) {
        actionLabel = String.format(Locale.ROOT, actionLabel, formatArgs);
      }
      options.addOption(actionLabel, OPTION_TEST_PREFIX + action.id());
    }
  }

  private void addMarketSelectionOptions(OptionPanelAPI options, CommittedSnapshotV1 current) {
    if (current.markets().size() <= 1) {
      return;
    }
    for (String instrumentId :
        limited(
            new ArrayList<String>(current.markets().keySet()),
            displaySettings.visibleMarketLimit())) {
      options.addOption(
          String.format(
              Locale.ROOT,
              label("sxb.ui.market.select", "Market: %s"),
              instrumentDisplayName(instrumentId)),
          OPTION_SELECT_MARKET_PREFIX + instrumentId);
    }
  }

  private void addCommoditySelectionOptions(OptionPanelAPI options) {
    if (!productQuoteView.isPresent()) {
      return;
    }
    for (ProductQuoteUiProvider.ProductQuoteV1 quote :
        limited(productQuoteView.get().quotes(), displaySettings.visibleMarketLimit())) {
      String selected =
          selectedCommodityKey != null && selectedCommodityKey.equals(quote.key()) ? "> " : "";
      options.addOption(
          String.format(
              Locale.ROOT,
              selected + productLabel("sxb.ui.commodity.select", "Commodity: %s", "商品：%s"),
              commodityDisplayName(quote.key())),
          OPTION_SELECT_COMMODITY_PREFIX + quote.key().optionToken());
    }
  }

  private void addCommodityActionOptions(OptionPanelAPI options) {
    if (!isCommodityDetailActive() || commodityCommandInFlight) {
      return;
    }
    if (commodityPreview.isPresent()) {
      options.addOption(
          productLabel("sxb.ui.commodity.confirm_action", "Confirm commodity action", "确认商品操作"),
          OPTION_COMMODITY_CONFIRM);
      options.addOption(
          productLabel("sxb.ui.commodity.cancel_action", "Cancel commodity review", "取消商品复核"),
          OPTION_COMMODITY_CANCEL_DRAFT);
      return;
    }
    options.addOption(
        productLabel("sxb.ui.commodity.edit_quantity", "Edit commodity quantity", "编辑商品数量"),
        OPTION_COMMODITY_QUANTITY_EDIT);
    options.addOption(
        productLabel("sxb.ui.commodity.preview_open", "Preview LONG open", "预览商品多头开仓"),
        OPTION_COMMODITY_PREVIEW_OPEN);
    if (selectedCommodityPosition().isPresent()) {
      options.addOption(
          productLabel("sxb.ui.commodity.preview_close", "Preview FIFO close", "预览 FIFO 平仓"),
          OPTION_COMMODITY_PREVIEW_CLOSE);
    }
  }

  private void addTradeOptions(OptionPanelAPI options, Optional<CommittedSnapshotV1> current) {
    options.addOption(
        String.format(
            Locale.ROOT,
            label("sxb.ui.order.buy_one", "Buy %d at market"),
            tradingSettings.primaryOrderQuantity()),
        OPTION_BUY_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            label("sxb.ui.order.buy_ten", "Buy %d at market"),
            tradingSettings.secondaryOrderQuantity()),
        OPTION_BUY_TEN);
    options.addOption(
        String.format(
            Locale.ROOT,
            label("sxb.ui.order.sell_one", "Sell %d at market"),
            tradingSettings.primaryOrderQuantity()),
        OPTION_SELL_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            label("sxb.ui.order.sell_ten", "Sell %d at market"),
            tradingSettings.secondaryOrderQuantity()),
        OPTION_SELL_TEN);
    options.addOption(
        String.format(
            Locale.ROOT,
            label("sxb.ui.order.limit_buy_one", "Buy %d at bid (limit)"),
            tradingSettings.primaryOrderQuantity()),
        OPTION_LIMIT_BUY_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            label("sxb.ui.order.limit_sell_one", "Sell %d at ask (limit)"),
            tradingSettings.primaryOrderQuantity()),
        OPTION_LIMIT_SELL_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            label("sxb.ui.order.stop_sell_one", "Protect %d units with %s%% stop"),
            tradingSettings.primaryOrderQuantity(),
            percent(tradingSettings.stopTriggerDiscountBps())),
        OPTION_STOP_SELL_ONE);
    options.addOption(
        label("sxb.ui.order.custom_market_buy", "Custom market buy"), OPTION_CUSTOM_MARKET_BUY);
    options.addOption(
        label("sxb.ui.order.custom_market_sell", "Custom market sell"), OPTION_CUSTOM_MARKET_SELL);
    options.addOption(
        label("sxb.ui.order.custom_limit_buy", "Custom limit buy"), OPTION_CUSTOM_LIMIT_BUY);
    options.addOption(
        label("sxb.ui.order.custom_limit_sell", "Custom limit sell"), OPTION_CUSTOM_LIMIT_SELL);
    options.addOption(
        label("sxb.ui.order.custom_stop_sell", "Custom stop price"), OPTION_CUSTOM_STOP_SELL);
    options.addOption(
        label("sxb.ui.order.toggle_time_in_force", "Order duration")
            + ": "
            + orderTimeInForceText(orderTimeInForce)
            + " / "
            + orderTimeInForceText(
                orderTimeInForce == TimeInForce.GTC ? TimeInForce.DAY : TimeInForce.GTC),
        OPTION_TOGGLE_TIME_IN_FORCE);
    OptionalLong sellable = sellableQuantity(current);
    if (sellable.isPresent()) {
      options.addOption(
          label("sxb.ui.order.sell_all_market", "Sell all at market"), OPTION_SELL_ALL_MARKET);
      options.addOption(
          label("sxb.ui.order.sell_all_limit", "Sell all at ask (limit)"), OPTION_SELL_ALL_LIMIT);
      options.addOption(
          String.format(
              Locale.ROOT,
              label("sxb.ui.order.stop_all", "Protect all with %s%% stop"),
              percent(tradingSettings.stopTriggerDiscountBps())),
          OPTION_STOP_ALL);
    }
  }

  private void addCancelOptions(OptionPanelAPI options, CommittedSnapshotV1 current) {
    for (OrderReadViewV1 view :
        limited(current.activeOrders(), displaySettings.visibleOrderLimit())) {
      // 标签刻意保持简短，但 optionData 保留乐观撤单命令所需的完整订单 ID。
      String label =
          label("sxb.ui.order.cancel", "Cancel")
              + " "
              + sideText(view.order().side())
              + " "
              + instrumentDisplayName(view.order().instrumentId())
              + " "
              + view.order().requestedQuantity().units();
      options.addOption(label, OPTION_CANCEL_PREFIX + view.order().orderId());
    }
  }

  private String formatMarket(GameMarketObservation market) {
    String industries =
        market.industryNames().isEmpty()
            ? label("sxb.ui.readonly.label.no_visible_industries", "No visible industries")
            : joinLimited(market.industryNames(), displaySettings.industryNamesPerMarketLimit());
    return "  "
        + market.name()
        + " ["
        + market.factionName()
        + "]  "
        + label("sxb.ui.readonly.label.size", "Size")
        + " "
        + market.size()
        + "  "
        + industries
        + "  "
        + label("sxb.ui.readonly.label.commodities", "Commodities")
        + " "
        + market.economicCommodityCount();
  }

  private String label(String key, String fallback) {
    return localization.text(key, fallback);
  }

  private String workspaceLabel(WorkspaceId workspace) {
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

  private String workspaceNavigationLabel(WorkspaceId workspace) {
    if (workspace == WorkspaceId.INSTRUMENT) {
      return label("sxb.ui.nav.instrument_short", "Trade");
    }
    if (workspace == WorkspaceId.COMPANY_RESEARCH) {
      return label("sxb.ui.nav.company_short", "Company");
    }
    return workspaceLabel(workspace);
  }

  private static WorkspaceId parseWorkspace(String id) {
    for (WorkspaceId workspace : WorkspaceId.navigationOrder()) {
      if (workspace.id().equals(id)) {
        return WorkspaceId.canonicalForNavigation(workspace);
      }
    }
    throw new IllegalArgumentException("unknown workspace id: " + id);
  }

  private static <T> List<T> limited(List<T> values, int maximum) {
    if (values.size() <= maximum) {
      return values;
    }
    return new ArrayList<T>(values.subList(0, maximum));
  }

  private static String joinLimited(List<String> values, int maximum) {
    List<String> shown = limited(values, maximum);
    String joined = String.join(", ", shown);
    if (values.size() > maximum) {
      joined += ", ...";
    }
    return joined;
  }

  /** 交易工作台的稳定区域标识。 */
  private enum WorkstationRegionId {
    HEADER,
    MARKET,
    QUOTE,
    CHART,
    TICKET
  }

  /** 一个区域只替换自己的工具提示元素，区域按钮的回调仍由终端统一处理。 */
  private static final class WorkstationRegion {
    private final WorkstationRegionId id;
    private final CustomPanelAPI panel;
    private final float x;
    private final float y;
    private final float width;
    private final List<UIComponentAPI> hosts = new ArrayList<UIComponentAPI>();
    private final List<ButtonChromeV1> buttons = new ArrayList<ButtonChromeV1>();
    private final List<ListRowChromeV1> listRows = new ArrayList<ListRowChromeV1>();

    private WorkstationRegion(
        WorkstationRegionId id, CustomPanelAPI panel, float x, float y, float width) {
      this.id = id;
      this.panel = panel;
      this.x = x;
      this.y = y;
      this.width = width;
    }

    private void clear() {
      for (UIComponentAPI host : hosts) {
        panel.removeComponent(host);
      }
      hosts.clear();
      buttons.clear();
      listRows.clear();
    }

    /** 记录真正挂到 CustomPanel 上的 Tooltip 宿主，区域重建时完整释放。 */
    private void addHost(UIComponentAPI host) {
      if (host != null) {
        hosts.add(host);
      }
    }

    private void addButtonChrome(
        float x, float y, float width, float height, boolean enabled, boolean accent) {
      buttons.add(new ButtonChromeV1(x - this.x, y - this.y, width, height, enabled, accent));
    }

    private void addListRowChrome(
        float x, float y, float width, float height, boolean selected, int rowIndex) {
      listRows.add(
          new ListRowChromeV1(
              x - this.x, y - this.y, width, height, selected, Math.max(0, rowIndex)));
    }
  }

  /** 原生 ButtonAPI 只提供填充色；该记录由区域 render 补画可见边界。 */
  private static final class ButtonChromeV1 {
    private final float x;
    private final float y;
    private final float width;
    private final float height;
    private final boolean enabled;
    private final boolean accent;

    private ButtonChromeV1(
        float x, float y, float width, float height, boolean enabled, boolean accent) {
      this.x = x;
      this.y = y;
      this.width = Math.max(1f, width);
      this.height = Math.max(1f, height);
      this.enabled = enabled;
      this.accent = accent;
    }
  }

  /** 列表行背景与选区脊线；不参与动作按钮边框绘制。 */
  private static final class ListRowChromeV1 {
    private final float x;
    private final float y;
    private final float width;
    private final float height;
    private final boolean selected;
    private final int rowIndex;

    private ListRowChromeV1(
        float x, float y, float width, float height, boolean selected, int rowIndex) {
      this.x = x;
      this.y = y;
      this.width = Math.max(1f, width);
      this.height = Math.max(1f, height);
      this.selected = selected;
      this.rowIndex = rowIndex;
    }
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

  /** 标的详情稳定 Tooltip 与其单行标签集合。 */
  private static final class QuotePanelState {
    private final TooltipMakerAPI tooltip;
    private final LabelAPI title;
    private final LabelAPI name;
    private final LabelAPI change;
    private final LabelAPI quote;
    private final LabelAPI session;
    private final LabelAPI position;
    private final LabelAPI risk;

    private QuotePanelState(
        TooltipMakerAPI tooltip,
        LabelAPI title,
        LabelAPI name,
        LabelAPI change,
        LabelAPI quote,
        LabelAPI session,
        LabelAPI position,
        LabelAPI risk) {
      this.tooltip = tooltip;
      this.title = title;
      this.name = name;
      this.change = change;
      this.quote = quote;
      this.session = session;
      this.position = position;
      this.risk = risk;
    }
  }

  /** 子区域按钮事件回到主终端；区域自身不拥有业务状态。 */
  private final class WorkstationRegionPlugin extends BaseCustomUIPanelPlugin {
    private final WorkstationRegionId id;
    private final Color backdropColor;
    private final float backdropAlpha;
    private PositionAPI position;

    private WorkstationRegionPlugin() {
      this(null, null, 0f);
    }

    private WorkstationRegionPlugin(
        WorkstationRegionId id, Color backdropColor, float backdropAlpha) {
      this.id = id;
      this.backdropColor = backdropColor;
      this.backdropAlpha = clamp01(backdropAlpha);
      this.position = null;
    }

    @Override
    public void positionChanged(PositionAPI nextPosition) {
      position = nextPosition;
      if (id == WorkstationRegionId.HEADER) {
        workstationHeaderLayoutDirty = true;
      } else if (id == WorkstationRegionId.QUOTE && contextHeaderUiRoot != null) {
        contextHeaderLayoutDirty = true;
      } else if (id == WorkstationRegionId.CHART && companyResearchUiRoot != null) {
        companyResearchLayoutDirty = true;
      } else if (id == WorkstationRegionId.CHART && marketScreenerUiRoot != null) {
        marketScreenerLayoutDirty = true;
      } else if (id == WorkstationRegionId.CHART && priceChartUiRoot != null) {
        priceChartLayoutDirty = true;
      } else if (id == WorkstationRegionId.CHART && readOnlyDataUiRoot != null) {
        readOnlyDataLayoutDirty = true;
      } else if (id == WorkstationRegionId.TICKET && staleInspectorUiRoot != null) {
        staleInspectorLayoutDirty = true;
      } else if (id == WorkstationRegionId.TICKET && tradingInspectorUiRoot != null) {
        tradingInspectorLayoutDirty = true;
      } else if (id == WorkstationRegionId.MARKET && marketWatchToggleUiRoot != null) {
        marketWatchToggleLayoutDirty = true;
      } else if (id == WorkstationRegionId.MARKET && marketRailUiRoot != null) {
        marketRailLayoutDirty = true;
      } else if (id == WorkstationRegionId.MARKET && companyRailUiRoot != null) {
        companyRailLayoutDirty = true;
      }
    }

    @Override
    public void renderBelow(float alphaMult) {
      if (position == null || position.getWidth() <= 0f || position.getHeight() <= 0f) {
        return;
      }
      float alpha = clamp01(alphaMult) * entryMainAlpha();
      if (backdropColor != null) {
        renderBackdrop(alpha);
      }
      renderListRowBackgrounds(alpha);
    }

    private void renderBackdrop(float alphaMult) {
      float left = position.getX();
      float top = position.getY() + position.getHeight();
      float effectiveAlpha = clamp01(backdropAlpha * clamp01(alphaMult));
      drawRoundedScreenShape(
          backdropColor,
          left,
          top,
          position.getWidth(),
          position.getHeight(),
          TradingWorkstationChromeV1.PANEL_RADIUS,
          effectiveAlpha,
          effectiveAlpha,
          true,
          1f);
    }

    /** 列表行背景先于行文字和透明 ButtonAPI 绘制，用斑马纹、悬浮和左侧脊线替代每行方框。 */
    private void renderListRowBackgrounds(float alphaMult) {
      if (id == null) {
        return;
      }
      WorkstationRegion region = workstationRegions.get(id);
      if (region == null || region.listRows.isEmpty()) {
        return;
      }
      float pointerX = Mouse.getX() - position.getX();
      float pointerY = position.getY() + position.getHeight() - Mouse.getY();
      float hostTop = position.getY() + position.getHeight();
      float alpha = clamp01(alphaMult);
      GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      for (ListRowChromeV1 row : region.listRows) {
        float left = position.getX() + row.x;
        float right = left + row.width;
        float top = hostTop - row.y;
        float bottom = top - row.height;
        boolean hovered =
            pointerX >= row.x
                && pointerX <= row.x + row.width
                && pointerY >= row.y
                && pointerY <= row.y + row.height;
        if (row.selected) {
          fillListRow(left, top, right, bottom, WORKSTATION_ACCENT, 0.13f * alpha);
        } else if (hovered) {
          fillListRow(left, top, right, bottom, WORKSTATION_INFO, 0.07f * alpha);
        } else if ((row.rowIndex & 1) != 0) {
          fillListRow(left, top, right, bottom, WORKSTATION_EDGE, 0.018f * alpha);
        }
        if (row.selected || hovered) {
          float ridgeWidth = row.selected ? 2.5f : 1.25f;
          fillListRow(
              left,
              top,
              left + ridgeWidth,
              bottom,
              row.selected ? WORKSTATION_ACCENT : WORKSTATION_INFO,
              (row.selected ? 0.92f : 0.58f) * alpha);
        }
      }
      GL11.glPopAttrib();
    }

    private void fillListRow(
        float left, float top, float right, float bottom, Color color, float alpha) {
      setFillColor(color, alpha);
      GL11.glBegin(GL11.GL_QUADS);
      GL11.glVertex2f(left, bottom);
      GL11.glVertex2f(right, bottom);
      GL11.glVertex2f(right, top);
      GL11.glVertex2f(left, top);
      GL11.glEnd();
    }

    @Override
    public void render(float alphaMult) {
      float alpha = clamp01(alphaMult) * entryMainAlpha();
      renderRetainedHeader(alpha);
      renderRetainedContextHeader(alpha);
      renderRetainedCompanyResearch(alpha);
      renderRetainedMarketScreener(alpha);
      renderRetainedPriceChart(alpha);
      renderRetainedReadOnlyData(alpha);
      renderRetainedStaleInspector(alpha);
      renderRetainedTradingInspector(alpha);
      renderRetainedCompanyRail(alpha);
      renderRetainedMarketRail(alpha);
      renderRetainedMarketToggles(alpha);
      renderControlChrome(alpha);
    }

    private void renderRetainedHeader(float alphaMult) {
      if (id != WorkstationRegionId.HEADER
          || position == null
          || workstationHeaderUiRoot == null
          || workstationHeaderView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      UiRect viewport =
          UiRect.viewport(Math.max(1f, position.getWidth()), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (workstationHeaderLayoutDirty) {
          workstationHeaderUiRoot.layout(viewport, renderContext);
          workstationHeaderLayoutDirty = false;
        }
        workstationHeaderUiRoot.paint(renderContext);
        navigationMarkerX = 0f;
        navigationMarkerWidth = 0f;
        TradingNavigationViewV1 navigation = workstationHeaderView.navigationView();
        for (Button button : navigation.primaryButtons()) {
          if (button.isSelected()) {
            navigationMarkerX = navigation.bounds().x() + button.bounds().x();
            navigationMarkerWidth = button.bounds().width();
            break;
          }
        }
      } finally {
        renderContext.popClip();
      }
    }

    private void renderRetainedContextHeader(float alphaMult) {
      if (id != WorkstationRegionId.QUOTE
          || position == null
          || contextHeaderUiRoot == null
          || contextHeaderView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      float viewWidth =
          contextHeaderWidth > 0
              ? Math.min(position.getWidth(), contextHeaderWidth)
              : position.getWidth();
      UiRect viewport =
          UiRect.viewport(Math.max(1f, viewWidth), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (contextHeaderLayoutDirty) {
          contextHeaderUiRoot.layout(viewport, renderContext);
          contextHeaderLayoutDirty = false;
        }
        contextHeaderUiRoot.paint(renderContext);
      } finally {
        renderContext.popClip();
      }
    }

    private void renderRetainedCompanyResearch(float alphaMult) {
      if (id != WorkstationRegionId.CHART
          || position == null
          || companyResearchUiRoot == null
          || companyResearchView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      float viewWidth =
          companyResearchWidth > 0f
              ? Math.min(position.getWidth(), companyResearchWidth)
              : position.getWidth();
      UiRect viewport =
          UiRect.viewport(Math.max(1f, viewWidth), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (companyResearchLayoutDirty) {
          companyResearchUiRoot.layout(viewport, renderContext);
          companyResearchLayoutDirty = false;
        }
        companyResearchUiRoot.paint(renderContext);
        setWorkstationPorthole(WorkspaceId.COMPANY_RESEARCH, companyResearchView.portholeBounds());
      } finally {
        renderContext.popClip();
      }
    }

    private void renderRetainedMarketScreener(float alphaMult) {
      if (id != WorkstationRegionId.CHART
          || position == null
          || marketScreenerUiRoot == null
          || marketScreenerView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      float viewWidth =
          marketScreenerWidth > 0f
              ? Math.min(position.getWidth(), marketScreenerWidth)
              : position.getWidth();
      UiRect viewport =
          UiRect.viewport(Math.max(1f, viewWidth), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (marketScreenerLayoutDirty) {
          marketScreenerUiRoot.layout(viewport, renderContext);
          marketScreenerLayoutDirty = false;
        }
        marketScreenerUiRoot.paint(renderContext);
      } finally {
        renderContext.popClip();
      }
    }

    private void renderRetainedReadOnlyData(float alphaMult) {
      if (id != WorkstationRegionId.CHART
          || position == null
          || readOnlyDataUiRoot == null
          || readOnlyDataView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      float viewWidth =
          readOnlyDataWidth > 0f
              ? Math.min(position.getWidth(), readOnlyDataWidth)
              : position.getWidth();
      UiRect viewport =
          UiRect.viewport(Math.max(1f, viewWidth), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (readOnlyDataLayoutDirty) {
          readOnlyDataUiRoot.layout(viewport, renderContext);
          readOnlyDataLayoutDirty = false;
        }
        readOnlyDataUiRoot.paint(renderContext);
        if (isSecondaryWorkspace(navigation.current())
            && navigation.current() != WorkspaceId.COMPANY_RESEARCH) {
          setWorkstationPorthole(navigation.current(), readOnlyDataView.portholeBounds());
        }
      } finally {
        renderContext.popClip();
      }
    }

    private void renderRetainedPriceChart(float alphaMult) {
      if (id != WorkstationRegionId.CHART
          || position == null
          || priceChartUiRoot == null
          || priceChartView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      float viewWidth =
          priceChartWidth > 0
              ? Math.min(position.getWidth(), priceChartWidth)
              : position.getWidth();
      UiRect viewport =
          UiRect.viewport(Math.max(1f, viewWidth), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (priceChartLayoutDirty) {
          priceChartUiRoot.layout(viewport, renderContext);
          priceChartLayoutDirty = false;
        }
        priceChartUiRoot.paint(renderContext);
      } finally {
        renderContext.popClip();
      }
    }

    private void renderRetainedStaleInspector(float alphaMult) {
      if (id != WorkstationRegionId.TICKET
          || position == null
          || staleInspectorUiRoot == null
          || staleInspectorView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      float viewWidth =
          staleInspectorWidth > 0f
              ? Math.min(position.getWidth(), staleInspectorWidth)
              : position.getWidth();
      UiRect viewport =
          UiRect.viewport(Math.max(1f, viewWidth), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (staleInspectorLayoutDirty) {
          staleInspectorUiRoot.layout(viewport, renderContext);
          staleInspectorLayoutDirty = false;
        }
        staleInspectorUiRoot.paint(renderContext);
      } finally {
        renderContext.popClip();
      }
    }

    private void renderRetainedTradingInspector(float alphaMult) {
      if (id != WorkstationRegionId.TICKET
          || position == null
          || tradingInspectorUiRoot == null
          || tradingInspectorView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      float viewWidth =
          tradingInspectorWidth > 0f
              ? Math.min(position.getWidth(), tradingInspectorWidth)
              : position.getWidth();
      UiRect viewport =
          UiRect.viewport(Math.max(1f, viewWidth), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (tradingInspectorLayoutDirty) {
          tradingInspectorUiRoot.layout(viewport, renderContext);
          tradingInspectorLayoutDirty = false;
        }
        tradingInspectorUiRoot.paint(renderContext);
        UiRect inspectorPorthole = UiRect.EMPTY;
        if (tradingInspectorView instanceof TradingTicketViewV1) {
          inspectorPorthole = ((TradingTicketViewV1) tradingInspectorView).portholeBounds();
        } else if (tradingInspectorView instanceof TradingPanelViewV1) {
          inspectorPorthole = ((TradingPanelViewV1) tradingInspectorView).portholeBounds();
        }
        setWorkstationInspectorPorthole(navigation.current(), inspectorPorthole);
      } finally {
        renderContext.popClip();
      }
    }

    private void renderRetainedMarketToggles(float alphaMult) {
      if (id != WorkstationRegionId.MARKET
          || position == null
          || marketWatchToggleUiRoot == null
          || marketWatchToggleView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      UiRect viewport =
          UiRect.viewport(Math.max(1f, position.getWidth()), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (marketWatchToggleLayoutDirty) {
          marketWatchToggleUiRoot.layout(viewport, renderContext);
          marketWatchToggleLayoutDirty = false;
        }
        marketWatchToggleUiRoot.paint(renderContext);
      } finally {
        renderContext.popClip();
      }
    }

    private void renderRetainedCompanyRail(float alphaMult) {
      if (id != WorkstationRegionId.MARKET
          || position == null
          || companyRailUiRoot == null
          || companyRailView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      float viewWidth =
          companyRailWidth > 0
              ? Math.min(position.getWidth(), companyRailWidth)
              : position.getWidth();
      UiRect viewport =
          UiRect.viewport(Math.max(1f, viewWidth), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (companyRailLayoutDirty) {
          companyRailUiRoot.layout(viewport, renderContext);
          companyRailLayoutDirty = false;
        }
        companyRailUiRoot.paint(renderContext);
        setWorkstationRailPorthole(WorkspaceId.COMPANY_RESEARCH, companyRailView.portholeBounds());
      } finally {
        renderContext.popClip();
      }
    }

    private void renderRetainedMarketRail(float alphaMult) {
      if (id != WorkstationRegionId.MARKET
          || position == null
          || marketRailUiRoot == null
          || marketRailView == null) {
        return;
      }
      StarsectorUiRenderContext renderContext =
          new StarsectorUiRenderContext(position, alphaMult, UiTheme.defaults());
      float viewWidth =
          marketRailWidth > 0
              ? Math.min(position.getWidth(), marketRailWidth)
              : position.getWidth();
      UiRect viewport =
          UiRect.viewport(Math.max(1f, viewWidth), Math.max(1f, position.getHeight()));
      renderContext.pushClip(viewport);
      try {
        if (marketRailLayoutDirty) {
          marketRailUiRoot.layout(viewport, renderContext);
          marketRailLayoutDirty = false;
        }
        marketRailUiRoot.paint(renderContext);
      } finally {
        renderContext.popClip();
      }
    }

    private void renderControlChrome(float alphaMult) {
      if (id == null) {
        return;
      }
      WorkstationRegion region = workstationRegions.get(id);
      if (region == null) {
        return;
      }
      GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glLineWidth(runtimeLineWidth(1f));
      float hostLeft = position.getX();
      float hostTop = position.getY() + position.getHeight();
      float pointerX = Mouse.getX() - position.getX();
      float pointerY = position.getY() + position.getHeight() - Mouse.getY();
      GL11.glBegin(GL11.GL_LINES);
      for (ButtonChromeV1 control : region.buttons) {
        Color color =
            !control.enabled
                ? WORKSTATION_GRID
                : control.accent ? WORKSTATION_ACCENT : WORKSTATION_EDGE;
        float left = hostLeft + control.x;
        float right = left + control.width;
        float top = hostTop - control.y;
        float bottom = top - control.height;
        boolean hovered =
            control.enabled
                && pointerX >= control.x
                && pointerX <= control.x + control.width
                && pointerY >= control.y
                && pointerY <= control.y + control.height;
        float lift = hovered ? 0.65f : 0f;
        float glow = hovered ? 1.2f : 1f;
        setLineColor(color, alphaMult * (control.enabled ? 0.88f : 0.52f) * glow);
        GL11.glVertex2f(left, bottom);
        GL11.glVertex2f(right, bottom);
        GL11.glVertex2f(right, bottom);
        GL11.glVertex2f(right, top);
        GL11.glVertex2f(right, top);
        GL11.glVertex2f(left, top);
        GL11.glVertex2f(left, top);
        GL11.glVertex2f(left, bottom);
        float corner = Math.min(5f, Math.min(control.width, control.height) * 0.24f);
        GL11.glVertex2f(left, bottom);
        GL11.glVertex2f(left + corner, bottom);
        GL11.glVertex2f(left, bottom);
        GL11.glVertex2f(left, bottom + corner);
        GL11.glVertex2f(right, top + lift);
        GL11.glVertex2f(right - corner, top + lift);
        GL11.glVertex2f(right, top + lift);
        GL11.glVertex2f(right, top + lift - corner);
        if (control.enabled && control.accent) {
          GL11.glVertex2f(left + 1f, top + lift);
          GL11.glVertex2f(Math.min(right - 1f, left + 14f), top + lift);
        }
      }
      GL11.glEnd();
      GL11.glPopAttrib();
    }

    @Override
    public void processInput(List<InputEventAPI> events) {
      if (events == null || events.isEmpty()) {
        return;
      }
      if (entryTitleMotionActive() || modalOverlayOpen()) {
        return;
      }
      if (id == WorkstationRegionId.HEADER) {
        for (InputEventAPI event : events) {
          if (event != null && !event.isConsumed() && dispatchRetainedHeaderInput(event)) {
            event.consume();
          }
        }
      }
      if (id == WorkstationRegionId.QUOTE && contextHeaderUiRoot != null) {
        dispatchRetainedViewEvents(contextHeaderUiRoot, events);
        return;
      }
      if (id == WorkstationRegionId.CHART && companyResearchUiRoot != null) {
        for (InputEventAPI event : events) {
          if (event != null && !event.isConsumed() && dispatchRetainedCompanyResearchInput(event)) {
            event.consume();
          }
        }
        return;
      }
      if (id == WorkstationRegionId.CHART && marketScreenerUiRoot != null) {
        dispatchRetainedViewEvents(marketScreenerUiRoot, events);
        return;
      }
      if (id == WorkstationRegionId.CHART && priceChartUiRoot != null) {
        dispatchRetainedViewEvents(priceChartUiRoot, events);
        return;
      }
      if (id == WorkstationRegionId.CHART && readOnlyDataUiRoot != null) {
        dispatchRetainedViewEvents(readOnlyDataUiRoot, events);
        return;
      }
      if (id == WorkstationRegionId.TICKET && staleInspectorUiRoot != null) {
        dispatchRetainedViewEvents(staleInspectorUiRoot, events);
        return;
      }
      if (id == WorkstationRegionId.TICKET && tradingInspectorUiRoot != null) {
        dispatchRetainedViewEvents(tradingInspectorUiRoot, events);
        return;
      }
      if (id == WorkstationRegionId.MARKET && companyRailUiRoot != null) {
        dispatchRetainedViewEvents(companyRailUiRoot, events);
        return;
      }
      if (id == WorkstationRegionId.MARKET && marketRailUiRoot != null) {
        dispatchRetainedViewEvents(marketRailUiRoot, events);
        return;
      }
      if (id == WorkstationRegionId.MARKET && marketWatchToggleUiRoot != null) {
        for (InputEventAPI event : events) {
          if (event != null && !event.isConsumed() && dispatchRetainedMarketToggleInput(event)) {
            event.consume();
          }
        }
      }
      if (id != WorkstationRegionId.CHART) {
        return;
      }
      for (InputEventAPI event : events) {
        if (handleChartScroll(event)) {
          event.consume();
        }
      }
    }

    private boolean dispatchRetainedHeaderInput(InputEventAPI event) {
      if (position == null || workstationHeaderUiRoot == null || event.isRepeat()) {
        return false;
      }
      int modifiers = event.isShiftDown() ? UiInputEventV1.MODIFIER_SHIFT : 0;
      if (event.isMouseMoveEvent()) {
        return workstationHeaderUiRoot.dispatchInput(
            StarsectorUiInputMapperV1.pointerMove(event, position));
      }
      if (event.isLMBDownEvent() || event.isLMBUpEvent()) {
        float localX = event.getX() - position.getX();
        float localY = position.getY() + position.getHeight() - event.getY();
        UiInputEventV1 normalized =
            event.isLMBDownEvent()
                ? UiInputEventV1.pointerDown(localX, localY, modifiers)
                : UiInputEventV1.pointerUp(localX, localY, modifiers);
        return workstationHeaderUiRoot.dispatchInput(normalized);
      }
      if (event.isKeyDownEvent() || event.isKeyUpEvent()) {
        int keyCode = event.getEventValue();
        if (keyCode != Keyboard.KEY_RETURN
            && keyCode != Keyboard.KEY_NUMPADENTER
            && keyCode != Keyboard.KEY_SPACE
            && keyCode != Keyboard.KEY_TAB) {
          return false;
        }
        UiInputEventV1 normalized =
            event.isKeyDownEvent()
                ? UiInputEventV1.keyDown(keyCode, modifiers)
                : UiInputEventV1.keyUp(keyCode, modifiers);
        return workstationHeaderUiRoot.dispatchInput(normalized);
      }
      return false;
    }

    private boolean dispatchRetainedCompanyResearchInput(InputEventAPI event) {
      if (position == null || companyResearchUiRoot == null || event.isRepeat()) {
        return false;
      }
      int modifiers = event.isShiftDown() ? UiInputEventV1.MODIFIER_SHIFT : 0;
      if (event.isMouseMoveEvent()) {
        return companyResearchUiRoot.dispatchInput(
            StarsectorUiInputMapperV1.pointerMove(event, position));
      }
      if (event.isLMBDownEvent() || event.isLMBUpEvent()) {
        float localX = event.getX() - position.getX();
        float localY = position.getY() + position.getHeight() - event.getY();
        UiInputEventV1 normalized =
            event.isLMBDownEvent()
                ? UiInputEventV1.pointerDown(localX, localY, modifiers)
                : UiInputEventV1.pointerUp(localX, localY, modifiers);
        return companyResearchUiRoot.dispatchInput(normalized);
      }
      if (event.isMouseScrollEvent()) {
        float localX = event.getX() - position.getX();
        float localY = position.getY() + position.getHeight() - event.getY();
        return companyResearchUiRoot.dispatchInput(
            UiInputEventV1.wheel(localX, localY, event.getEventValue()));
      }
      if (event.isKeyDownEvent() || event.isKeyUpEvent()) {
        int keyCode = event.getEventValue();
        if (keyCode != Keyboard.KEY_RETURN
            && keyCode != Keyboard.KEY_NUMPADENTER
            && keyCode != Keyboard.KEY_SPACE
            && keyCode != Keyboard.KEY_TAB
            && keyCode != Keyboard.KEY_LEFT
            && keyCode != Keyboard.KEY_RIGHT
            && keyCode != Keyboard.KEY_UP
            && keyCode != Keyboard.KEY_DOWN) {
          return false;
        }
        UiInputEventV1 normalized =
            event.isKeyDownEvent()
                ? UiInputEventV1.keyDown(keyCode, modifiers)
                : UiInputEventV1.keyUp(keyCode, modifiers);
        return companyResearchUiRoot.dispatchInput(normalized);
      }
      return false;
    }

    private void dispatchRetainedViewEvents(UiRoot root, List<InputEventAPI> events) {
      StarsectorUiInputDispatchV1.dispatchAll(root, position, events);
    }

    private boolean dispatchRetainedMarketToggleInput(InputEventAPI event) {
      if (position == null || marketWatchToggleUiRoot == null || event.isRepeat()) {
        return false;
      }
      int modifiers = event.isShiftDown() ? UiInputEventV1.MODIFIER_SHIFT : 0;
      if (event.isMouseMoveEvent()) {
        return marketWatchToggleUiRoot.dispatchInput(
            StarsectorUiInputMapperV1.pointerMove(event, position));
      }
      if (event.isLMBDownEvent() || event.isLMBUpEvent()) {
        float localX = event.getX() - position.getX();
        float localY = position.getY() + position.getHeight() - event.getY();
        UiInputEventV1 normalized =
            event.isLMBDownEvent()
                ? UiInputEventV1.pointerDown(localX, localY, modifiers)
                : UiInputEventV1.pointerUp(localX, localY, modifiers);
        return marketWatchToggleUiRoot.dispatchInput(normalized);
      }
      if (event.isKeyDownEvent() || event.isKeyUpEvent()) {
        int keyCode = event.getEventValue();
        if (keyCode != Keyboard.KEY_RETURN
            && keyCode != Keyboard.KEY_NUMPADENTER
            && keyCode != Keyboard.KEY_SPACE
            && keyCode != Keyboard.KEY_TAB) {
          return false;
        }
        UiInputEventV1 normalized =
            event.isKeyDownEvent()
                ? UiInputEventV1.keyDown(keyCode, modifiers)
                : UiInputEventV1.keyUp(keyCode, modifiers);
        return marketWatchToggleUiRoot.dispatchInput(normalized);
      }
      return false;
    }

    @Override
    public void buttonPressed(Object buttonId) {
      TradingTerminalDialogPlugin.this.buttonPressed(buttonId);
    }
  }

  private void updatePositionCloseCardLabels() {
    if (activeTradingTicketView == null) {
      return;
    }
    if (activeTradingTicketView.hasText("position-close-percentage")) {
      activeTradingTicketView
          .text("position-close-percentage")
          .setText(positionClosePercentageText());
    }
    if (activeTradingTicketView.hasText("position-close-quantity")) {
      activeTradingTicketView.text("position-close-quantity").setText(positionCloseQuantityText());
    }
  }

  /** 账户页使用的按工具聚合持仓摘要。 */
  private static final class PositionAggregate {
    private long units;
    private long costMinor;
    private boolean overflow;

    private void add(CashTradingAccountReadViewV1.LotV1 position) {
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
  private static final class SectorBreadthAccumulator {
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
  private final class MarketSectorAggregate {
    private final String sectorId;
    private final String name;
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

    private boolean hasChange() {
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

    private String returnText() {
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
  private static final class MarketSectorAggregateComparator
      implements Comparator<MarketSectorAggregate>, Serializable {
    private static final long serialVersionUID = 1L;

    @Override
    public int compare(MarketSectorAggregate left, MarketSectorAggregate right) {
      int byMagnitude = Double.compare(Math.abs(right.averagePpm()), Math.abs(left.averagePpm()));
      return byMagnitude != 0 ? byMagnitude : left.name.compareTo(right.name);
    }
  }

  /** 按绝对涨跌幅度排列行业摘要，幅度相同则按名称稳定排序。 */
  private static final class SectorBreadthComparator
      implements Comparator<SectorBreadthAccumulator>, Serializable {
    private static final long serialVersionUID = 1L;

    @Override
    public int compare(SectorBreadthAccumulator left, SectorBreadthAccumulator right) {
      int byMagnitude = Double.compare(Math.abs(right.average()), Math.abs(left.average()));
      return byMagnitude != 0 ? byMagnitude : left.name.compareTo(right.name);
    }
  }

  private static final class CommittedOrderContext {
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
  private enum AssetFilter {
    WATCHLIST,
    STOCKS,
    FUTURES,
    POSITIONS
  }

  /** 左侧自选表排序方式。 */
  private enum MarketSort {
    CHANGE,
    MARKET_CAP
  }

  /** 订单页只显示真实活动委托的非终态筛选。 */
  private enum OrderFilter {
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
  private enum AccountActivityMode {
    LEDGER,
    FILLS,
    RISK;

    private String id() {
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
  private enum ChartMode {
    LINE,
    CANDLE
  }

  /** 原生订单票据方向。 */
  private enum TicketSide {
    BUY,
    SELL
  }

  /** 原生买入票据的融资口径。 */
  private enum TicketFinancing {
    CASH,
    MARGIN_LONG,
    SHORT_OPEN,
    SHORT_CLOSE
  }

  /** 原生订单票据执行模式。 */
  private enum TicketMode {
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
  private enum NumericInputTarget {
    QUANTITY,
    PRICE,
    EXIT_PLAN_PRICE,
    EXIT_PLAN_PERCENT,
    CREDITS_DEPOSIT,
    CREDITS_WITHDRAW
  }

  /** 退出触发价的输入口径：绝对价格或相对持仓成本的盈亏百分比。 */
  private enum ExitPlanTriggerBasis {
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
  private enum ExitPlanMode {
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
}
