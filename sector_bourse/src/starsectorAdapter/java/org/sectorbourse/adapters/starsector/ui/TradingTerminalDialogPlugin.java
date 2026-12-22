/*
 * 职责：承载交易终端对话框生命周期、原生面板与文字回退、布局绘制和 Starsector 输入事件入口。
 * 输入/输出：组合 TradingTerminalSessionController，消费只读快照并输出原生工作台、文本回退和输入路由。
 * 不变量：主入口不持有第二套业务状态；命令只从 controller 最近已提交快照构造，内核确认前不改资产。
 * 线程/生命周期：游戏对象、UI 根、布局和绘制只在战役主线程操作；对话框关闭后立即断开组件树。
 * 持久化/ABI：不直接写存档或账本；只通过 controller 的命令端口和只读 provider 读写宿主边界。
 * 已知限制：原生工作站失败时回退文本选项；完整 GL 裁剪、输入法和实机焦点仍需后端门禁验证。
 * 最近修改：2026-12-23。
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
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import org.sectorbourse.adapters.starsector.StarsectorCampaignTime;
import org.sectorbourse.adapters.starsector.diagnostics.RuntimePerformanceTelemetryV1;
import org.sectorbourse.adapters.starsector.diagnostics.SectorBourseDiagnosticLog;
import org.sectorbourse.adapters.starsector.nativebridge.LiveRuntimeClientV1;
import org.sectorbourse.adapters.starsector.observation.GameEconomySnapshot;
import org.sectorbourse.adapters.starsector.observation.GameMarketObservation;
import org.sectorbourse.adapters.starsector.observation.GameRuntimeIdentity;
import org.sectorbourse.adapters.starsector.trading.CashOrderTicketFactoryV1;
import org.sectorbourse.adapters.starsector.trading.OrderTicketQuantityProjectionV1;
import org.sectorbourse.adapters.starsector.ui.StarsectorMarketReturnPresentationProjectionV1.ViewV1;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.AccountActivityMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.AssetFilter;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.ChartMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.ExitPlanMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.ExitPlanTriggerBasis;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.MarketSectorAggregate;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.MarketSort;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.NumericInputTarget;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.OrderFilter;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.PositionAggregate;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.TicketFinancing;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.TicketMode;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionController.TicketSide;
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
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.contracts.company.CompanyCatalogEntryV1;
import org.sectorbourse.contracts.company.CompanyCategoryResolverV1;
import org.sectorbourse.contracts.company.CompanyLifecycleBlockerV1;
import org.sectorbourse.contracts.company.CompanyLifecycleReasonCodeV1;
import org.sectorbourse.contracts.company.CompanyLifecycleStateV1;
import org.sectorbourse.contracts.economy.IndustryDisruptionProjectionV1;
import org.sectorbourse.contracts.execution.OrderSide;
import org.sectorbourse.contracts.execution.OrderType;
import org.sectorbourse.contracts.execution.fill.FillStagedCommitMarketStateV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveEntryV1;
import org.sectorbourse.contracts.journal.CompanyNewsArchiveSnapshotV1;
import org.sectorbourse.contracts.ledger.LedgerTransactionKind;
import org.sectorbourse.contracts.ledger.Money;
import org.sectorbourse.contracts.market.Price;
import org.sectorbourse.contracts.order.MarginLeverageV1;
import org.sectorbourse.contracts.order.OrderReadViewV1;
import org.sectorbourse.contracts.order.OrderStatus;
import org.sectorbourse.contracts.order.OrderV2;
import org.sectorbourse.contracts.order.TimeInForce;
import org.sectorbourse.contracts.participant.PublicMarketSignalKindV1;
import org.sectorbourse.contracts.participant.PublicMarketSignalV1;
import org.sectorbourse.contracts.persistence.PersistenceSaveEventV1;
import org.sectorbourse.contracts.persistence.PersistenceStatusSummaryV1;
import org.sectorbourse.contracts.risk.StockRiskPositionValuationV1;
import org.sectorbourse.contracts.risk.StockRiskSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.contracts.runtime.AccountLedgerEventV1;
import org.sectorbourse.contracts.runtime.AccountUnrealizedPnlReadViewV1;
import org.sectorbourse.contracts.runtime.CashTradingAccountReadViewV1;
import org.sectorbourse.contracts.runtime.CommittedPriceSampleV1;
import org.sectorbourse.contracts.runtime.CompanyFinancialProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyLifecycleTerminalStatusReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationGapReadViewV1;
import org.sectorbourse.contracts.runtime.CompanyValuationReadViewV1;
import org.sectorbourse.contracts.runtime.RiskAccountProjectionReadViewV1;
import org.sectorbourse.contracts.runtime.TerminalTradingSettingsV1;
import org.sectorbourse.contracts.wallet.WalletRecoverySnapshotV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1;
import org.sectorbourse.contracts.wallet.WalletRecoveryStatusV1.WalletShortTransactionStatusKindV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.CompanySearchStateV1;
import org.sectorbourse.ui.CreditAmountFormatterPortV1;
import org.sectorbourse.ui.MarketWatchColumnLayoutV1;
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
import org.sectorbourse.ui.PriceChartViewportV1;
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
 * 交易终端的 Starsector 对话框、布局绘制与输入入口。
 *
 * <p>入口只组合 {@link TradingTerminalSessionController}，负责游戏生命周期、GPU 绘制、retained 组件树与事件转发；
 * 会话状态、只读投影缓存、动作分发和交易命令由 controller 持有，不在此处保留第二份实现。
 */
public final class TradingTerminalDialogPlugin
    implements InteractionDialogPlugin, CustomVisualDialogDelegate, CustomUIPanelPlugin {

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

  private static final Color TRANSPARENT_CONTROL = new Color(0, 0, 0, 0);

  private static final Color WORKSTATION_MA5 = new Color(180, 83, 9);

  private static final Color WORKSTATION_MA10 = new Color(37, 99, 235);

  private static final Color WORKSTATION_MA20 = new Color(124, 58, 237);

  private static final Color WORKSTATION_GLASS_TINT =
      new Color(TradingWorkstationPortholeV1.GLASS_TINT_RGB);
  private static final Color WORKSTATION_RIM_TINT =
      new Color(TradingWorkstationChromeV1.GLASS_RIM_TINT_RGB, true);
  private static final Color WORKSTATION_RIM_HIGHLIGHT =
      new Color(TradingWorkstationChromeV1.GLASS_RIM_HIGHLIGHT_RGB, true);
  private static final Color WORKSTATION_PORTHOLE_EDGE_LIGHT = new Color(0xffdff8fc);
  private static final Color[] WORKSTATION_PORTHOLE_BAND_COLORS = {
    new Color(0xffd7dde5), new Color(0xffcdd4dc), new Color(0xffbcc5cf), new Color(0xffaeb7c2)
  };
  private static final Color WORKSTATION_PORTHOLE_OUTER = new Color(0xff6b7280);
  private static final Color WORKSTATION_PORTHOLE_INNER = new Color(0xff3f4a57);
  private static final Color WORKSTATION_PORTHOLE_RIVET = new Color(0xff7b8794);
  private static final Color WORKSTATION_PORTHOLE_RIVET_LIGHT = new Color(0xffe8ecf1);

  private static final long WORKSTATION_REFRESH_INTERVAL_NANOS = 250_000_000L;

  private static final long POINTER_RELEASE_GRACE_NANOS = 500_000_000L;

  private static final int[] CANDLE_BATCH_DIRECTIONS = {1, -1, 0};

  private static final float MARKET_SPARKLINE_COLUMN_WIDTH = 48f;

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

  /** 当前 hover 区域的共享强调段；仅区域或布局几何引用变化时重建。 */
  private WorkstationRegionId hoverAccentRegion;

  private TradingWorkstationLayoutV1.Bounds hoverAccentBounds;

  private List<TradingWorkstationChromeV1.SegmentV1> hoverAccentSegments = Collections.emptyList();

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

  private CompanyResearchSectionV1 companySectionSlideFrom;

  private long companySectionSlideStartNanos = Long.MIN_VALUE;

  private boolean companyResearchLayoutDirty;

  private float companyResearchWidth;

  private UiRoot marketScreenerUiRoot;

  private MarketScreenerViewV1 marketScreenerView;

  private boolean marketScreenerLayoutDirty;

  private float marketScreenerWidth;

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

  /** 防止 processInput 与 advance 对同一次关闭重复调用。 */
  private boolean workstationClosing;

  /** 首个 UI 渲染生命周期异常只记录一次，避免每帧刷日志或把异常送回引擎主循环。 */
  private boolean uiRenderFailureLogged;

  /** 交易与订单页共用底部活动托盘页签。 */
  /** 当前图表可见区域的宿主坐标。 */
  private float lastChartDrawX;

  private float lastChartDrawBottom;

  private float lastChartDrawWidth;

  private float lastChartDrawHeight;

  /** 商品图表稳态绘制只保留当前几何、内容与光标的派生快照。 */
  private final WorkstationChartDrawCacheV1 workstationChartDrawCache =
      new WorkstationChartDrawCacheV1();

  /** 常驻游标/视口读数标签，避免十字光标移动时重建整个图表区域。 */
  private LabelAPI chartReadoutLabel;

  /** 图表底部三个日期锚点；数据身份变化时原地更新文本。 */
  private List<LabelAPI> chartAxisLabels = Collections.emptyList();

  /** 图表右侧价格锚点；可见窗口或缩放变化时原地更新文本。 */
  private List<LabelAPI> chartPriceAxisLabels = Collections.emptyList();

  /** 标的详情使用的稳定行标签；每 tick 只改文字，不重建 Tooltip 子树。 */
  private QuotePanelState quotePanelState;

  /** 当前 MA/MACD/KDJ 的技术指标读数，固定在图表下缘显示。 */
  private LabelAPI chartIndicatorLegendLabel;

  /** 覆盖整个工作台的最后添加 Modal 宿主，负责暗幕和输入隔离。 */
  private CustomPanelAPI numericInputModalHost;

  /** 仓位退出计划 Modal；只承载真实高级条件订单，不直接成交。 */
  private CustomPanelAPI exitPlanModalHost;

  private UiRoot exitPlanUiRoot;

  private TradingOverlayPanelV1 exitPlanPanelView;

  /** 公司目录人工迁移 Modal；与退出计划共用 retained 覆层和输入所有权。 */
  private CustomPanelAPI companyCatalogMigrationModalHost;

  private UiRoot companyCatalogMigrationUiRoot;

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

  /** 本次打开是否已记录原生面板创建成功。 */
  private boolean nativeWorkstationReported;

  /** 本次打开是否已记录战役时钟推进。 */
  private boolean workstationClockAdvanceReported;

  /** 最近记录的图表点数，避免逐帧写日志。 */
  private int lastLoggedChartPointCount = -1;

  /** 最近记录的图表 tick。 */
  private long lastLoggedChartTick = Long.MIN_VALUE;

  /** 最近记录的图表标的。 */
  private String lastLoggedChartInstrumentId;

  /** 最近驱动数据区域重建的显示指纹；内部历史增长但显示不变时不重建。 */
  private String lastWorkstationDataFingerprint;

  /** 与显示指纹配对的不变运行时快照；引用变化即代表权威数据变化。 */
  private CommittedSnapshotV1 lastWorkstationDataSnapshot;

  private boolean lastWorkstationSnapshotPresent;

  /** 图表在面板内容坐标中的左偏移。 */
  private float workstationChartX;

  /** 图表在面板内容坐标中的上偏移。 */
  private float workstationChartY;

  /** 图表分配高度。 */
  private float workstationChartHeight;

  /** init 后由游戏持有的对话框句柄。 */
  private InteractionDialogAPI dialog;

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
    this.session =
        new TradingTerminalSessionController(
            snapshotProvider,
            initialSnapshot,
            runtimeProvider,
            commandProvider,
            persistenceStatusProvider,
            companyCatalogMigrationPort,
            localization,
            creditAmountFormatter,
            displaySettings,
            tradingSettings,
            productQuoteProvider,
            dividendUiProvider,
            dividendCommandPort,
            testTools);
    this.session.attachUiHooks(
        new TradingTerminalSessionController.UiHooks() {

          @Override
          public void render() {
            TradingTerminalDialogPlugin.this.render();
          }

          @Override
          public void renderLocal() {
            TradingTerminalDialogPlugin.this.renderLocal();
          }

          @Override
          public void rebuildChartRegion() {
            TradingTerminalDialogPlugin.this.rebuildWorkstationRegion(WorkstationRegionId.CHART);
          }

          @Override
          public void shiftMarketPage(int delta) {
            TradingTerminalDialogPlugin.this.shiftMarketPage(delta);
          }

          @Override
          public void shiftMarketScreenerPage(int delta) {
            TradingTerminalDialogPlugin.this.shiftMarketScreenerPage(delta);
          }

          @Override
          public boolean refreshCompanyRailContentInPlace() {
            return TradingTerminalDialogPlugin.this.refreshCompanyRailContentInPlace();
          }

          @Override
          public void setCompanyRailSearchText(String text) {
            if (TradingTerminalDialogPlugin.this.companyRailView != null) {
              TradingTerminalDialogPlugin.this.companyRailView.setSearchText(text);
            }
          }

          @Override
          public void refreshNumericInputOverlay() {
            TradingTerminalDialogPlugin.this.refreshNumericInputOverlay();
          }

          @Override
          public void clearNumericInputView() {
            TradingTerminalDialogPlugin.this.numericInputUiRoot = null;
            TradingTerminalDialogPlugin.this.numericInputView = null;
          }

          @Override
          public void clearCompanyRailFocus() {
            if (TradingTerminalDialogPlugin.this.companyRailUiRoot != null) {
              TradingTerminalDialogPlugin.this.companyRailUiRoot.requestFocus(null);
            }
          }

          @Override
          public String currentNumericInputText(String fallback) {
            return TradingTerminalDialogPlugin.this.numericInputView == null
                ? fallback
                : TradingTerminalDialogPlugin.this.numericInputView.text().trim();
          }

          @Override
          public void openNumericInput(NumericInputTarget target) {
            TradingTerminalDialogPlugin.this.openNumericInput(target);
          }

          @Override
          public void openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType ticketType) {
            TradingTerminalDialogPlugin.this.openCustomQuantityDialog(ticketType);
          }

          @Override
          public void openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType ticketType) {
            TradingTerminalDialogPlugin.this.openCustomPriceDialog(ticketType);
          }

          @Override
          public void openCustomCreditsDialog(boolean deposit) {
            TradingTerminalDialogPlugin.this.openCustomCreditsDialog(deposit);
          }

          @Override
          public void openCommodityQuantityEditor() {
            TradingTerminalDialogPlugin.this.openCommodityQuantityEditor();
          }

          @Override
          public void closeWorkstation() {
            TradingTerminalDialogPlugin.this.closeWorkstation();
          }

          @Override
          public void refreshChartReadoutLabel() {
            TradingTerminalDialogPlugin.this.refreshChartReadoutLabel();
          }
        });
  }

  @Override
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification =
          "The game owns the dialog lifecycle; copying this live UI handle would break callbacks.")
  public void init(InteractionDialogAPI interactionDialog) {
    session.uiRuntimeLog.resetSessionBuffer();
    this.dialog = interactionDialog;
    session.numericInputTarget = null;
    this.numericInputModalHost = null;
    this.numericInputUiRoot = null;
    this.numericInputView = null;
    session.numericInputDraft = "";
    session.numericInputError = null;
    this.exitPlanModalHost = null;
    this.exitPlanUiRoot = null;
    this.exitPlanPanelView = null;
    session.exitPlanModalOpen = false;
    session.exitPlanMode = ExitPlanMode.TAKE_PROFIT;
    session.exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;
    session.exitPlanPriceDraft = "";
    session.exitPlanPercentDraft = "10";
    session.exitPlanQuantityPercentage =
        TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT;
    session.exitPlanTrailingDistanceBps = 500;
    session.exitPlanError = null;
    this.companyCatalogMigrationModalHost = null;
    this.companyCatalogMigrationUiRoot = null;
    session.companyCatalogMigrationModalOpen = false;
    session.companyCatalogMigrationPreview = null;
    session.companyCatalogMigrationResult = null;
    session.campaignPauseIntent = null;
    session.performanceSessionId = UUID.randomUUID().toString();
    session.performanceReportWritten = false;
    RuntimePerformanceTelemetryV1.beginSession();
    session.runtimeSnapshot = Optional.empty();
    session.displayRuntimeSnapshot = Optional.empty();
    session.lastRuntimeFailureCode = null;
    session.renderedRuntime = Optional.empty();
    session.displayRuntime = Optional.empty();
    session.captureCampaignTimeState();
    session.escapeWasDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    this.workstationClosing = false;
    this.uiRenderFailureLogged = false;
    session.refreshCompanyCatalogMigrationPreview();
    this.entryTitleMotion = null;
    this.entryTitleOverlay = null;
    this.entryTitleUiRoot = null;
    this.entryTitleViewport = null;
    this.entryTitleCompletionLogged = false;
    session.chartViewport = PriceChartViewportV1.initial(0);
    session.chartPriceViewport = PriceChartPriceViewportV1.initial();
    session.chartViewportPreset = null;
    session.chartViewInstrumentId = null;
    session.chartCrosshairVisible = false;
    session.chartHoveredCandleIndex = -1;
    session.chartDragActive = false;
    session.chartDragLastPointerX = 0f;
    session.ticketCloseMode = false;
    session.positionClosePercentageDraft =
        TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT;
    session.watchlistInstrumentIds.clear();
    session.marketRegionRebuildRequested = false;
    this.workstationMarketUniverse = Collections.emptySet();
    this.workstationPositionUniverse = Collections.emptySet();
    session.watchlistInitialized = session.loadWatchlistPreference();
    session.marketPage = 0;
    if (session.navigation.current() == WorkspaceId.MARKETS) {
      session.assetFilter = AssetFilter.STOCKS;
    }
    session.marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
    session.marketScreenerPage = 0;
    session.marketSectorFilter = null;
    this.clearContextHeaderView();
    this.clearMarketScreenerView();
    this.clearPriceChartView();
    session.companyListPage = 0;
    session.marketGroupByFaction = false;
    session.companySearchState = new CompanySearchStateV1();
    session.companyFactionFilterId = null;
    session.companyIndustryFilterId = null;
    session.companyStatusFilter = null;
    this.clearCompanyRailView();
    session.orderFilter = OrderFilter.ALL;
    session.terminalOrderHistory = false;
    session.selectedOrderId = null;
    session.accountActivityMode = AccountActivityMode.LEDGER;
    session.accountActivityPage = 0;
    this.chartReadoutLabel = null;
    this.quotePanelState = null;
    this.chartAxisLabels = Collections.emptyList();
    this.chartPriceAxisLabels = Collections.emptyList();
    this.chartIndicatorLegendLabel = null;
    session.chartProjectionSnapshot = null;
    session.chartHistorySnapshot = null;
    session.chartHistoryInstrumentId = null;
    session.chartHistoryCache = Collections.emptyList();
    session.directPriceHistorySnapshot = null;
    session.directPriceHistoryInstrumentId = null;
    session.directPriceHistoryCache = Collections.emptyList();
    session.periodReturnCachePeriod = null;
    session.periodReturnCacheRuntime = null;
    session.periodReturnCacheDay = Long.MIN_VALUE;
    session.periodReturnSummaries = Collections.emptyMap();
    session.marketPerformancePeriod = session.loadMarketPerformancePeriodPreference();
    session.chartProjectionInstrumentId = null;
    session.chartProjectionPeriod = null;
    session.chartProjectionCache = Collections.emptyList();
    session.chartRenderSource = null;
    session.chartRenderStartIndex = -1;
    session.chartRenderEndIndex = -1;
    session.chartRenderIndicator = null;
    session.chartRenderSeries = null;
    session.chartOverlaySnapshot = null;
    session.chartOverlayInstrumentId = null;
    session.chartOverlayPointCount = -1;
    session.chartOverlayTick = Long.MIN_VALUE;
    session.chartOverlayPeriod = null;
    session.chartOverlayCache = Collections.emptyList();
    session.chartEventSnapshot = null;
    session.chartEventInstrumentId = null;
    session.chartEventPeriod = null;
    session.chartEventStartIndex = -1;
    session.chartEventEndExclusive = -1;
    session.chartEventMarkerCache = Collections.emptyList();
    session.riskTimelineSnapshot = null;
    session.riskTimelineCache = null;
    session.selectedCommodityKey = null;
    session.commodityQuantityDraft = "1";
    session.commodityPreview = Optional.empty();
    session.commodityPreviewClose = false;
    session.commodityCommandInFlight = false;
    session.commodityActionMessage = null;
    session.commodityActionMessageError = false;
    session.commodityBook = Optional.empty();
    session.commodityBookIdentity = null;
    session.commodityBookAuthoritySequence = -1L;
    session.commodityBookReadError = null;
    session.commodityBookRefreshRequested = false;
    session.productQuoteView = Optional.empty();
    session.productQuoteViewHistoryKey = null;
    session.productQuoteRefreshRequested = session.productQuoteProvider.isPresent();
    session.productQuoteReadError = null;
    session.dividendProjection = Optional.empty();
    session.dividendRefreshRequested = session.dividendUiProvider.isPresent();
    session.dividendReadError = null;
    session.pendingDividendClaimId = null;
    session.dividendActionMessage = null;
    session.dividendActionMessageError = false;
    session.commodityChartProjectionView = null;
    session.commodityChartProjectionKey = null;
    session.commodityChartProjectionPeriod = null;
    session.commodityChartProjectionCache = Collections.emptyList();
    this.lastWorkstationRefreshNanos = System.nanoTime();
    this.nativeWorkstationReported = false;
    session.workstationRebuildPending = false;
    this.workstationClockAdvanceReported = false;
    session.lastMarketClockDay = Long.MIN_VALUE;
    session.lastMarketClockTick = -1;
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
      session.nativeWorkstation = workstationRoot != null;
      if (!session.nativeWorkstation) {
        throw new IllegalStateException("custom panel did not initialize its workstation");
      }
      try {
        StarsectorVisualDialogTransparencyV1.configureInteractionDialog(dialog);
        StarsectorVisualDialogTransparencyV1.configureCustomVisual(workstationRoot);
      } catch (RuntimeException | LinkageError failure) {
        // 透明化是视觉增强；回调已经完成时必须保留自定义工作站和输入链。
        session.logUiWarning(
            "transparency configuration failed; keeping custom workstation", failure);
      }
      session.logUiSummary(
          "terminalOpen width="
              + workstationWidth
              + " height="
              + workstationHeight
              + " loggingDetailed="
              + session.displaySettings.uiLoggingDetailed());
    } catch (RuntimeException | LinkageError failure) {
      session.logUiWarning("native workstation creation failed; using text fallback", failure);
      deactivateWorkstationToTextFallback();
    }
    session.refreshProductQuotes(true);
    session.refreshDividendView(true);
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
    session.nativeWorkstation = false;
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
    session.marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
    session.marketScreenerPage = 0;
    session.marketSectorFilter = null;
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
    session.numericInputTarget = null;
    numericInputModalHost = null;
    numericInputUiRoot = null;
    numericInputView = null;
    session.numericInputDraft = "";
    session.numericInputError = null;
    companyCatalogMigrationModalHost = null;
    companyCatalogMigrationUiRoot = null;
    session.companyCatalogMigrationModalOpen = false;
    session.companyCatalogMigrationResult = null;
    session.companyCatalogMigrationPreview = null;
    session.runtimeSnapshot = Optional.empty();
    session.displayRuntimeSnapshot = Optional.empty();
    session.lastRuntimeFailureCode = null;
    session.renderedRuntime = Optional.empty();
    session.displayRuntime = Optional.empty();
    workstationCallbacks = dialogCallbacks;
    workstationContent = null;
    workstationWorkspace = null;
    navigationSlideFromWorkspace = null;
    navigationSlideStartNanos = Long.MIN_VALUE;
    session.assetFilterSlideFrom = null;
    session.assetFilterSlideStartNanos = Long.MIN_VALUE;
    session.chartPeriodSlideFrom = null;
    session.chartPeriodSlideStartNanos = Long.MIN_VALUE;
    companySectionSlideFrom = null;
    companySectionSlideStartNanos = Long.MIN_VALUE;
    workstationShowMarketWatch = false;
    session.workstationInspectorOpen = true;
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
    session.companyResearchSection = CompanyResearchSectionV1.OVERVIEW;
    session.companyResearchSelectionKey = "";
    session.companyNewsPage = 0;
    companyResearchLayoutDirty = false;
    companyResearchWidth = 0f;
    clearReadOnlyDataView();
    clearStaleInspectorView();
    clearTradingInspectorView();
    clearMarketScreenerView();
    clearPriceChartView();
    session.nativeWorkstation = true;
    workstationClosing = false;
    uiRenderFailureLogged = false;
    entryTitleMotion = new EntryTitleCrossfadeV1(session.displaySettings.reduceMotion());
    entryTitleOverlay = new EntryTitleOverlayV1(entryTitleMotion);
    entryTitleUiRoot = new UiRoot(entryTitleOverlay);
    entryTitleViewport = null;
    entryTitleCompletionLogged = !entryTitleMotion.isActive();
    lastEntryTitleAdvanceNanos = System.nanoTime();
    session.escapeWasDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    if (!session.productQuoteView.isPresent()) {
      session.refreshProductQuotes(true);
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
    session.escapeWasDown = true;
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
    if (!session.nativeWorkstation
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
        clamp01(alpha * 0.34f),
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
            clamp01(TradingWorkstationSurfaceV1.MARKET * alpha),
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
          clamp01(TradingWorkstationSurfaceV1.CHART * alpha),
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
            clamp01(TradingWorkstationSurfaceV1.TICKET * alpha),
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

  @Override
  public void render(float alphaMult) {
    if (!session.nativeWorkstation
        || workstationClosing
        || workstationPosition == null
        || workstationLayout == null) {
      return;
    }
    long renderStartNanos = System.nanoTime();
    RuntimePerformanceTelemetryV1.recordFrame(session.campaignDiagnostics, renderStartNanos);
    try {
      try {
        renderFrame(alphaMult);
      } catch (RuntimeException | LinkageError failure) {
        handleUiRenderFailure("render", failure);
      }
    } finally {
      RuntimePerformanceTelemetryV1.recordRenderDuration(
          session.campaignDiagnostics, System.nanoTime() - renderStartNanos);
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
    if (session.numericInputTarget == null) {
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
    session.logUiSummary("entryCrossfade=complete source=" + reason);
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
    session.workstationRebuildPending = true;
    completeEntryMotion("render-fallback");
    try {
      session.logUiWarning("render lifecycle failed operation=" + operation, failure);
    } catch (RuntimeException | LinkageError loggingFailure) {
      return;
    }
  }

  /** 对话框关闭后立即断开引擎面板树引用，阻止隐藏控件继续保留输入、绘制和内存。 */
  private void releaseWorkstationReferences() {
    if (!session.performanceReportWritten && !session.performanceSessionId.isEmpty()) {
      session.performanceReportWritten = true;
      Optional<String> report =
          RuntimePerformanceTelemetryV1.writeReport(
              session.campaignDiagnostics, session.performanceSessionId);
      if (report.isPresent()) {
        session.logUiSummary("performanceReport=" + report.get());
      }
    }
    session.nativeWorkstation = false;
    session.workstationRebuildPending = false;
    session.campaignPauseIntent = null;
    workstationRoot = null;
    workstationContent = null;
    workstationLayout = null;
    workstationInspectorBounds = null;
    workstationWorkspace = null;
    navigationSlideFromWorkspace = null;
    navigationSlideStartNanos = Long.MIN_VALUE;
    session.assetFilterSlideFrom = null;
    session.assetFilterSlideStartNanos = Long.MIN_VALUE;
    session.chartPeriodSlideFrom = null;
    session.chartPeriodSlideStartNanos = Long.MIN_VALUE;
    companySectionSlideFrom = null;
    companySectionSlideStartNanos = Long.MIN_VALUE;
    workstationShowMarketWatch = false;
    session.workstationInspectorOpen = true;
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
    session.marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
    session.marketScreenerPage = 0;
    session.marketSectorFilter = null;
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
    session.businessTitleSnapshot = null;
    session.businessTitleCache.clear();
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
    session.selectedCatalogCompanyId = null;
    companyCatalogMigrationModalHost = null;
    companyCatalogMigrationUiRoot = null;
    session.companyCatalogMigrationModalOpen = false;
    session.companyCatalogMigrationResult = null;
    numericInputModalHost = null;
    session.numericInputTarget = null;
    session.numericInputDraft = "";
    session.numericInputError = null;
    session.ticketAutoBatch = true;
    exitPlanModalHost = null;
    exitPlanUiRoot = null;
    exitPlanPanelView = null;
    session.exitPlanModalOpen = false;
    session.exitPlanMode = ExitPlanMode.TAKE_PROFIT;
    session.exitPlanTriggerBasis = ExitPlanTriggerBasis.RETURN_PERCENT;
    session.exitPlanPriceDraft = "";
    session.exitPlanPercentDraft = "10";
    session.exitPlanQuantityPercentage =
        TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT;
    session.exitPlanTrailingDistanceBps = 500;
    session.exitPlanError = null;
    numericInputUiRoot = null;
    numericInputView = null;
    session.runtimeSnapshot = Optional.empty();
    session.displayRuntimeSnapshot = Optional.empty();
    session.lastRuntimeFailureCode = null;
    session.renderedRuntime = Optional.empty();
    session.displayRuntime = Optional.empty();
    session.committedRuntimeRevision = null;
    session.riskProjectionSnapshot = null;
    session.riskProjectionRuntime = null;
    session.riskProjectionInstrumentId = null;
    session.riskProjectionCache = null;
    session.riskTimelineSnapshot = null;
    session.riskTimelineCache = null;
    session.instrumentMetadataSnapshot = null;
    session.instrumentMetadataRuntime = null;
    session.companyByInstrumentId = Collections.emptyMap();
    session.companyFinancialProjectionClassificationHash = null;
    session.companyFinancialProjectionDay = Long.MIN_VALUE;
    session.companyFinancialProjectionCatalogMode = false;
    session.companyFinancialProjectionByInstrument = Collections.emptyMap();
    session.companyDisruptionProjectionByInstrument = Collections.emptyMap();
    session.clearCompanyValuationCache();
    session.companyNewsArchiveSnapshot = null;
    session.companyNewsArchiveRuntime = null;
    session.companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
    session.chartProjectionSnapshot = null;
    session.chartHistorySnapshot = null;
    session.chartHistoryInstrumentId = null;
    session.chartHistoryCache = Collections.emptyList();
    session.directPriceHistorySnapshot = null;
    session.directPriceHistoryInstrumentId = null;
    session.directPriceHistoryCache = Collections.emptyList();
    session.periodReturnCachePeriod = null;
    session.periodReturnCacheRuntime = null;
    session.periodReturnCacheDay = Long.MIN_VALUE;
    session.periodReturnSummaries = Collections.emptyMap();
    session.chartProjectionInstrumentId = null;
    session.chartProjectionPeriod = null;
    session.chartProjectionCache = Collections.emptyList();
    session.clearChartHotpathCaches();
    session.chartRenderSource = null;
    session.chartRenderStartIndex = -1;
    session.chartRenderEndIndex = -1;
    session.chartRenderIndicator = null;
    session.chartRenderSeries = null;
    session.chartOverlaySnapshot = null;
    session.chartOverlayInstrumentId = null;
    session.chartOverlayPointCount = -1;
    session.chartOverlayTick = Long.MIN_VALUE;
    session.chartOverlayPeriod = null;
    session.chartOverlayCache = Collections.emptyList();
    session.chartEventSnapshot = null;
    session.chartEventInstrumentId = null;
    session.chartEventPeriod = null;
    session.chartEventStartIndex = -1;
    session.chartEventEndExclusive = -1;
    session.chartEventMarkerCache = Collections.emptyList();
    session.snapshot = Optional.empty();
    activeWorkstationRegion = null;
    session.marketPage = 0;
    session.marketScreenerMode = MarketScreenerContentV1.ViewV1.LIST;
    session.marketScreenerPage = 0;
    session.marketSectorFilter = null;
    session.companyListPage = 0;
    session.marketGroupByFaction = false;
    session.companySearchState = new CompanySearchStateV1();
    session.companyFactionFilterId = null;
    session.companyIndustryFilterId = null;
    session.companyStatusFilter = null;
    session.orderFilter = OrderFilter.ALL;
    session.terminalOrderHistory = false;
    session.selectedOrderId = null;
    session.accountActivityMode = AccountActivityMode.LEDGER;
    session.accountActivityPage = 0;
    session.uiRuntimeLog.flush();
    session.uiRuntimeLog.resetSessionBuffer();
    session.campaignDiagnostics = null;
  }

  private StarsectorUiRenderContext renderContext(float alphaMult) {
    return new StarsectorUiRenderContext(workstationPosition, alphaMult, UiTheme.defaults());
  }

  private void updateHoveredWorkstationRegion() {
    if (session.numericInputTarget != null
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

  private WorkstationRegionId firstHoveredWorkstationRegion(float localX, float localY) {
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

  private WorkstationRegionId containedWorkstationRegion(
      WorkstationRegionId id, float localX, float localY) {
    TradingWorkstationLayoutV1.Bounds bounds = workstationRegionBounds(id);
    return bounds != null
            && bounds.width() > 0f
            && bounds.height() > 0f
            && contains(bounds, localX, localY)
        ? id
        : null;
  }

  private void applyHoveredHeaderSlot(TradingWorkstationHeaderLayoutV1.SlotV1 nextSlot) {
    if (Objects.equals(hoveredHeaderSlot, nextSlot)) {
      return;
    }
    hoveredHeaderSlot = nextSlot;
    if (workstationHeaderView != null && workstationHeaderView.setHoveredSlot(nextSlot)) {
      workstationHeaderLayoutDirty = true;
    }
  }

  private boolean workstationInspectorVisible() {
    return workstationShowInspector
        && workstationInspectorBounds != null
        && session.workstationInspectorOpen;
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
        || session.navigation == null
        || session.navigation.current() != workstationPortholeWorkspace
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
        || session.navigation == null
        || session.navigation.current() != workstationInspectorPortholeWorkspace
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
        || session.navigation == null
        || session.navigation.current() != workstationRailPortholeWorkspace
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
   * 填充带单个圆角舷窗开口的面板。
   *
   * <p>按开口上下边界直接切成三条带，开口内不写入任何像素，底层 Campaign 星图保持可见。该路径每帧执行，使用固定 顺序绘制，不创建边界集合或临时排序。
   */
  private void drawRoundedLocalWithHole(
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
  private void fillRoundedHoleCornerPockets(Color color, UiRect hole, float strength) {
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

  private void drawPortholeRivet(float centerX, float centerY, float strength) {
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
  private void drawHoveredPanelAccents(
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
          || session.companyCatalogMigrationModalOpen
          || session.numericInputTarget != null
          || session.exitPlanModalOpen) {
        ModalInputCaptureV1.captureResidual(events);
      }
    }
  }

  private boolean modalOverlayOpen() {
    return session.companyCatalogMigrationModalOpen
        || session.numericInputTarget != null
        || session.exitPlanModalOpen;
  }

  private void processInputEvents(List<InputEventAPI> events) {
    // 空格只切换战役时钟，不改变运行时快照、订单代际或市场 tick；输入框获得事件时优先由其自行消费。
    boolean modalInputActiveAtStart = modalOverlayOpen();
    for (InputEventAPI event : events) {
      if (session.companyCatalogMigrationModalOpen) {
        if (dispatchRetainedOverlayEvent(
            companyCatalogMigrationUiRoot,
            companyCatalogMigrationModalHost,
            event,
            session::closeCompanyCatalogMigrationModal)) {
          event.consume();
        }
        continue;
      }
      if (session.numericInputTarget != null) {
        if (dispatchRetainedOverlayEvent(
            numericInputUiRoot, numericInputModalHost, event, session::cancelNumericInput)) {
          event.consume();
        }
        continue;
      }
      if (session.exitPlanModalOpen) {
        if (dispatchRetainedOverlayEvent(
            exitPlanUiRoot, exitPlanModalHost, event, session::closeExitPlanModal)) {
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
        session.escapeWasDown = true;
        closeWorkstation();
        event.consume();
        return;
      }
      if (event.getEventValue() == Keyboard.KEY_SPACE) {
        session.toggleCampaignPause();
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
    session.companySearchState.setQuery(value == null ? "" : value);
    session.companyListPage = 0;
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
    session.companyListPage = 0;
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
        || !session.isCommodityWorkspaceActive()
        || session.numericInputTarget != null
        || session.exitPlanModalOpen
        || !session.workstationChartVisible
        || session.navigation.current() != WorkspaceId.INSTRUMENT
        || !chartPointerWithinPlot(event.getX(), event.getY())) {
      return false;
    }
    int wheel = event.getEventValue();
    if (wheel == 0) {
      return false;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles = session.currentChartCandles();
    if (candles.isEmpty()) {
      return false;
    }
    session.ensureChartViewport(session.workstationChartInstrumentId, candles.size());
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
      session.updateChartViewportWithoutRebuild(session.chartViewport.zoomAt(xAnchor, wheel > 0));
      PriceChartRenderSeriesV1 series = session.chartRenderSeries(candles);
      session.chartPriceViewport =
          session.chartPriceViewport.zoomAt(
              yAnchor, wheel > 0, series.renderMinimumRaw(), series.renderMaximumRaw());
    } else if (shift) {
      session.updateChartViewportWithoutRebuild(session.chartViewport.zoomAt(xAnchor, wheel > 0));
    } else {
      PriceChartRenderSeriesV1 series = session.chartRenderSeries(candles);
      session.chartPriceViewport =
          session.chartPriceViewport.zoomAt(
              yAnchor, wheel > 0, series.renderMinimumRaw(), series.renderMaximumRaw());
    }
    session.clearChartHover();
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
        || !session.nativeWorkstation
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
      session.logUiSummary("action=" + TradingTerminalSessionController.safeActionId(optionData));
      session.logUiDetailed(
          "actionClass=" + (optionData == null ? "null" : optionData.getClass().getName()));
      session.handleOptionSelected(optionText, optionData);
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
  private void recoverFromUiFailure(String operation, Throwable failure) {
    session.logUiWarning("ui recovery operation=" + operation, failure);
    completeEntryMotion("ui-error");
    session.numericInputTarget = null;
    session.numericInputDraft = "";
    session.numericInputError = null;
    numericInputUiRoot = null;
    numericInputView = null;
    exitPlanUiRoot = null;
    exitPlanPanelView = null;
    session.exitPlanModalOpen = false;
    companyCatalogMigrationUiRoot = null;
    session.companyCatalogMigrationModalOpen = false;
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
      session.logUiWarning("ui recovery cleanup failed", cleanupFailure);
    } finally {
      numericInputModalHost = null;
      exitPlanModalHost = null;
      companyCatalogMigrationModalHost = null;
    }
    try {
      session.setFeedback(
          session.label(
              "sxb.ui.action.failed", "The interface action failed; no order was submitted."),
          true);
    } catch (RuntimeException | LinkageError feedbackFailure) {
      session.logUiWarning("ui recovery feedback failed", feedbackFailure);
    }
    try {
      render();
    } catch (RuntimeException | LinkageError renderFailure) {
      session.workstationRebuildPending = true;
      session.logUiWarning("ui recovery render failed", renderFailure);
    }
  }

  /** 打开票据键盘数值输入，不创建嵌套 CustomVisualDialog。 */
  private void openNumericInput(NumericInputTarget target) {
    if (companyRailUiRoot != null) {
      companyRailUiRoot.requestFocus(null);
    }
    session.numericInputTarget = Objects.requireNonNull(target, "target");
    switch (target) {
      case QUANTITY:
        session.numericInputDraft = session.orderQuantityDraft;
        break;
      case PRICE:
        session.numericInputDraft = session.orderPriceDraft;
        break;
      case EXIT_PLAN_PRICE:
        session.numericInputDraft = session.exitPlanPriceDraft;
        break;
      case EXIT_PLAN_PERCENT:
        session.numericInputDraft = session.exitPlanPercentDraft;
        break;
      case CREDITS_DEPOSIT:
        session.numericInputDraft = Long.toString(session.tradingSettings.walletDepositCredits());
        break;
      case CREDITS_WITHDRAW:
        session.numericInputDraft =
            Long.toString(session.tradingSettings.walletWithdrawalCredits());
        break;
      default:
        throw new AssertionError("unreachable numeric input target");
    }
    session.numericInputError = null;
    session.escapeWasDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    renderLocal();
  }

  @Override
  public void optionMousedOver(String optionText, Object optionData) {
    // 终端没有依赖悬停的隐藏状态；所有命令都必须显式选择。
  }

  @Override
  public void advance(float amount) {
    if (!session.nativeWorkstation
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

  private void advanceFrame() {
    if (session.workstationRebuildPending) {
      session.workstationRebuildPending = false;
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
        session.escapeWasDown = true;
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
    if (session.numericInputTarget != null || session.exitPlanModalOpen) {
      // 浮层由 InputEventAPI 单次转发；这里继续轮询会让 Enter/Esc 重复执行或关闭主终端。
      return;
    }
    pollChartPointerInput();
    updateHoveredWorkstationRegion();
    boolean escapeDown = Keyboard.isKeyDown(Keyboard.KEY_ESCAPE);
    if (escapeDown && !session.escapeWasDown) {
      session.escapeWasDown = true;
      closeWorkstation();
      return;
    }
    session.escapeWasDown = escapeDown;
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
        session.logUiDetailed("campaignClockAdvance=true");
      }
      lastWorkstationClockTimestamp = timestamp;
      refreshWorkstationHeaderLabels();
    }
    boolean marketClockChanged = session.marketClockNeedsAdvance(timestamp);
    if (marketClockChanged) {
      session.runtimeProvider.advanceMarketClock(
          StarsectorCampaignTime.normalizeTimestamp(timestamp));
    }
    boolean runtimeChanged = marketClockChanged && session.committedRuntimeChanged();
    boolean productQuotesRefreshed =
        (session.productQuoteRefreshRequested
                || (runtimeChanged && session.isProductQuoteVisible()))
            && session.refreshProductQuotes(false);
    boolean commodityBookRefreshed =
        (session.commodityBookRefreshRequested
                || (productQuotesRefreshed && session.isCommodityDetailActive()))
            && session.refreshCommodityBook(false);
    boolean dividendViewRefreshed =
        (session.dividendRefreshRequested
                || (runtimeChanged && session.isDividendWorkspaceActive()))
            && session.refreshDividendView(false);
    if (!refreshPulse) {
      if (productQuotesRefreshed || commodityBookRefreshed || dividendViewRefreshed) {
        refreshWorkstationDataRegions();
      }
      return;
    }
    if (runtimeChanged) {
      session.refreshEconomySnapshot(false);
      CommittedSnapshotV1 previousRuntime = session.runtimeSnapshot.orElse(null);
      session.runtimeSnapshot =
          renderRuntimeSession(session.nativeWorkstation ? null : dialog.getTextPanel());
      session.logRuntimeDataChange(previousRuntime, session.runtimeSnapshot.orElse(null));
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

  private boolean hasAnyRetainedPointerCapture() {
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

  private static boolean hasPointerCapture(UiRoot root) {
    return root != null && root.hasPointerCapture();
  }

  private static void releaseRetainedPointerCapture(UiRoot root) {
    if (hasPointerCapture(root)) {
      root.releasePointerCapture();
    }
  }

  private void refreshWorkstationHeaderLabels() {
    if (workstationHeaderView != null) {
      workstationHeaderView.setContent(workstationHeaderContent(workstationHeaderNavigation));
      workstationHeaderView.setPauseControl(
          session.campaignTimeControlLabel(), session.campaignTimePaused());
      workstationHeaderLayoutDirty = true;
    }
  }

  private String[] campaignClockLines() {
    if (Global.getSector() == null || Global.getSector().getClock() == null) {
      return new String[] {
        session.label("sxb.ui.clock.date_unavailable", "DATE --"),
        session.label("sxb.ui.clock.time_unavailable", "--:--")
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
    if (!session.nativeWorkstation || workstationRegions.isEmpty()) {
      render();
      return;
    }
    refreshWorkstationHeaderLabels();
    Optional<CommittedSnapshotV1> displayed = session.displaySnapshot();
    CommittedSnapshotV1 currentSnapshot = displayed.orElse(null);
    boolean snapshotPresent = displayed.isPresent();
    String fingerprint = session.workstationDataFingerprint();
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
        && (session.marketRegionRebuildRequested
            || localStateChanged
            || !updateWorkstationMarketRows())) {
      rebuildWorkstationRegion(WorkstationRegionId.MARKET);
      session.marketRegionRebuildRequested = false;
    }
    if (localStateChanged) {
      rebuildWorkstationRegion(WorkstationRegionId.QUOTE);
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
      rebuildWorkstationRegion(WorkstationRegionId.TICKET);
    } else {
      refreshWorkstationQuoteRegion();
      if (session.navigation.current() == WorkspaceId.INSTRUMENT) {
        refreshChartDynamicLabels();
      } else if (isSecondaryWorkspace(session.navigation.current())) {
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
        rebuildWorkstationRegion(WorkstationRegionId.TICKET);
      }
    }
    session.logUiDetailed(
        "regionRefresh elapsedMs=" + ((System.nanoTime() - startedNanos) / 1_000_000L));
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
    if (session.navigation.current() == WorkspaceId.INSTRUMENT
        && quotePanelState != null
        && session.displaySnapshot().isPresent()) {
      updateStableQuotePanel(
          quotePanelState.tooltip, session.displaySnapshot().get(), quote.width());
      return;
    }
    rebuildWorkstationRegion(WorkstationRegionId.QUOTE);
  }

  private void openCommodityQuantityEditor() {
    if (TradingTerminalSessionController.STOCK_ONLY_PRODUCT_SCOPE) {
      return;
    }
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            240f,
            session.productLabel("sxb.ui.input.quantity_title", "Commodity quantity", "商品数量"),
            session.productLabel(
                "sxb.ui.input.quantity_prompt", "Enter a whole number of units.", "输入整数单位数量。"),
            session.commodityQuantityDraft,
            session.label("sxb.ui.command.submit", "Confirm"),
            session.label("sxb.ui.command.cancel", "Cancel"),
            session.label(
                "sxb.ui.input.invalid",
                "The value is invalid. Check the amount, quantity, and decimal places."),
            value -> {
              long quantity =
                  TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parseQuantity(value);
              session.commodityQuantityDraft = Long.toString(quantity);
              session.commodityPreview = Optional.empty();
              session.commodityActionMessage = null;
            });
    input.setOnDismissed(this::restoreWorkstationAfterInput);
    dialog.showCustomVisualDialog(460f, 280f, input);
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
    if (session.navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
      return updateWorkstationCompanyRows();
    }
    if (session.assetFilter == AssetFilter.FUTURES) {
      return updateCommodityMarketRows();
    }
    Optional<CommittedSnapshotV1> displayed = session.displaySnapshot();
    if (!displayed.isPresent()) {
      return false;
    }
    CommittedSnapshotV1 current = displayed.get();
    if (!workstationMarketUniverse.equals(current.markets().keySet())) {
      return false;
    }
    if (session.assetFilter == AssetFilter.POSITIONS
        && !workstationPositionUniverse.equals(
            TradingTerminalSessionController.heldInstrumentIds(current))) {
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
              session.marketWatchNameText(instrumentId), Math.max(1f, columns.nameWidth() - 2f));
      String change =
          workstationMarketContent.shortenString(
              session.marketWatchChangeText(current, instrumentId, market),
              Math.max(1f, columns.changeWidth() - 2f));
      if (name == null || name.isEmpty()) {
        name = session.marketWatchNameText(instrumentId);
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
        session.logUiDetailed(
            "marketRow instrument="
                + session.instrumentSectorCode(instrumentId)
                + " old=\""
                + previousText
                + "\" new=\""
                + nextText
                + "\"");
      }
      boolean selected = instrumentId.equals(session.selectedInstrumentId);
      Color rowColor =
          selected ? WORKSTATION_ACCENT : marketChangeColor(current, instrumentId, market);
      nameLabel.setColor(rowColor);
      changeLabel.setColor(rowColor);
      if (button.isChecked() != selected) {
        button.setChecked(selected);
      }
    }
    if (changedRows > 0) {
      session.logUiSummary("marketRowsChanged=" + changedRows);
    }
    return true;
  }

  /** 商品行只原地更新真实报价文本；集合变化时交回区域重建。 */
  private boolean updateCommodityMarketRows() {
    if (!session.productQuoteView.isPresent()) {
      return false;
    }
    List<ProductQuoteUiProvider.ProductQuoteV1> quotes =
        TradingTerminalSessionController.limited(
            session.productQuoteView.get().quotes(),
            TradingTerminalSessionController.MAX_RENDERED_WATCHLIST_ROWS);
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
      String text = session.commodityMarketRowText(quote);
      String identity = quote.key().identity();
      if (!text.equals(workstationMarketButtonTexts.get(identity))) {
        button.setText(text);
        workstationMarketButtonTexts.put(identity, text);
        changed++;
      }
      boolean selected =
          session.selectedCommodityKey != null && session.selectedCommodityKey.equals(quote.key());
      if (button.isChecked() != selected) {
        button.setChecked(selected);
      }
    }
    if (changed > 0) {
      session.logUiSummary("commodityRowsChanged=" + changed);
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

  private static MarketWatchColumnLayoutV1.Layout marketWatchColumnLayout(float rowWidth) {
    return MarketWatchColumnLayoutV1.resolve(Math.max(1f, rowWidth), MARKET_SPARKLINE_COLUMN_WIDTH);
  }

  private Color marketChangeColor(
      CommittedSnapshotV1 snapshot, String instrumentId, FillStagedCommitMarketStateV1 market) {
    ViewV1 summary = session.marketReturnSummary(snapshot, instrumentId, market);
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
        6,
        TradingListWindowV1.rowCapacity(
            height, 92f, 22f, TradingTerminalSessionController.MAX_RENDERED_WATCHLIST_ROWS));
  }

  private static int marketPageCount(List<String> allIds, int pageCapacity) {
    return TradingListWindowV1.pageCount(allIds.size(), Math.max(1, pageCapacity));
  }

  /** 切换行情表页码；数据集合和排序保持不变，只替换当前可见行。 */
  private void shiftMarketPage(int delta) {
    if (!session.nativeWorkstation
        || workstationLayout == null
        || !session.displaySnapshot().isPresent()
        || !workstationShowMarketWatch) {
      return;
    }
    if (session.navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
      int capacity =
          CompanyRailViewV1.rowCapacity(
              Math.max(1, Math.round(workstationLayout.marketWatch().height())),
              session.companyFiltersActive());
      List<String> allKeys = session.companySelectionKeys(session.displaySnapshot().get());
      int pageCount = marketPageCount(allKeys, capacity);
      int nextPage = Math.max(0, Math.min(pageCount - 1, session.companyListPage + delta));
      if (nextPage == session.companyListPage) {
        return;
      }
      session.companyListPage = nextPage;
      if (refreshCompanyRailContentInPlace()) {
        return;
      }
      session.marketRegionRebuildRequested = true;
      renderLocal();
      return;
    }
    int capacity = activeMarketRowCapacity();
    List<String> allIds = session.marketIdsForWatchlist(session.displaySnapshot().get());
    int pageCount = marketPageCount(allIds, capacity);
    int nextPage = Math.max(0, Math.min(pageCount - 1, session.marketPage + delta));
    if (nextPage == session.marketPage) {
      return;
    }
    session.marketPage = nextPage;
    session.marketRegionRebuildRequested = true;
    renderLocal();
  }

  private int activeMarketRowCapacity() {
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    if (marketRailUiRoot != null && marketRailView != null) {
      return MarketRailViewV1.rowCapacity(
          Math.max(1, Math.round(marketBounds.height())),
          session.navigation.current() != WorkspaceId.MARKETS);
    }
    return marketRowCapacity(marketBounds.height() - 12f);
  }

  private void rebuildWorkstationRegion(WorkstationRegionId id) {
    session.logUiDetailed("regionRebuild=" + id);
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
        if (session.navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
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
            && session.navigation.current() == WorkspaceId.INSTRUMENT
            && quotePanelState != null
            && session.displaySnapshot().isPresent()) {
          updateStableQuotePanel(
              quotePanelState.tooltip, session.displaySnapshot().get(), quote.width());
          break;
        }
        beginWorkstationRegion(WorkstationRegionId.QUOTE);
        buildWorkstationQuoteRegion(quote.x(), quote.y(), quote.width(), quote.height());
        break;
      case CHART:
        TradingWorkstationLayoutV1.Bounds chartBounds = workstationLayout.chart();
        beginWorkstationRegion(WorkstationRegionId.CHART);
        if (isSecondaryWorkspace(session.navigation.current())) {
          buildSecondaryWorkspaceContent(
              session.navigation.current(),
              chartBounds.x(),
              chartBounds.width(),
              chartBounds.height());
        } else if (session.navigation.current() == WorkspaceId.MARKETS) {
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

  private void closeWorkstation() {
    if (workstationClosing) {
      return;
    }
    workstationClosing = true;
    session.escapeWasDown = true;
    session.logUiSummary("terminalClose");
    session.uiRuntimeLog.flush();
    if (session.nativeWorkstation && workstationCallbacks != null) {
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
    return session.snapshot.orElse(null);
  }

  @Override
  public Map<String, MemoryAPI> getMemoryMap() {
    return Collections.emptyMap();
  }

  private void render() {
    if (dialog == null) {
      return;
    }
    session.refreshEconomySnapshot(false);
    TextPanelAPI text = session.nativeWorkstation ? null : dialog.getTextPanel();
    if (text != null) {
      text.clear();
      text.addPara(session.localization.text(TerminalLocalization.KEY_TITLE, "Sector Bourse"));
      text.addPara(
          session.localization.text(TerminalLocalization.KEY_BANNER, "Live trading terminal."),
          Color.LIGHT_GRAY);
      text.addPara(
          session.label("sxb.ui.workspace.current", "Workspace")
              + ": "
              + session.workspaceLabel(session.navigation.current()),
          Color.CYAN);
      renderPersistenceStatus(text);
    }
    CommittedSnapshotV1 previousRuntime = session.runtimeSnapshot.orElse(null);
    // 先刷新已提交运行时事实，再重建选项，确保展示的代际、订单版本和市场 tick 与玩家可选择的命令一致。
    session.runtimeSnapshot = renderRuntimeSession(text);
    session.logRuntimeDataChange(previousRuntime, session.runtimeSnapshot.orElse(null));
    session.refreshCommodityBook(false);
    if (text != null && !session.displaySnapshot().isPresent() && session.isProductQuoteVisible()) {
      if (session.isCommodityWorkspaceActive()) {
        renderCommodityDirectoryText(text);
      }
      if (session.isCommodityDetailActive()) {
        renderCommodityQuoteText(text);
      }
    }
    if (text != null && session.navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
      renderDividendText(text);
    }
    if (text != null) {
      renderFeedback(text);
    }
    if (text != null && session.navigation.current() == WorkspaceId.DIAGNOSTICS) {
      if (!session.snapshot.isPresent()) {
        text.addPara(
            session.localization.text(
                TerminalLocalization.KEY_UNAVAILABLE,
                "The game economy could not be read. No data was changed."),
            Color.ORANGE);
      } else {
        renderSnapshot(text, session.snapshot.get());
      }
    }
    if (session.nativeWorkstation) {
      configureWorkstationEscapeOption();
      if (!session.workstationRebuildPending) {
        rebuildWorkstation();
      }
    } else {
      configureOptions(session.runtimeSnapshot);
    }
  }

  /** 仅本地 UI 状态变化时重排原生区域，不重复读取运行时和游戏经济快照。 */
  private void renderLocal() {
    if (dialog == null || workstationClosing) {
      return;
    }
    if (session.nativeWorkstation) {
      configureWorkstationEscapeOption();
      if (!session.workstationRebuildPending) {
        rebuildWorkstation();
      }
    } else {
      configureOptions(session.runtimeSnapshot);
    }
  }

  private void configureWorkstationEscapeOption() {
    OptionPanelAPI options = dialog.getOptionPanel();
    options.clearOptions();
    if (session.nativeWorkstation) {
      // 原生版工作台自绘关闭按钮与全局 Esc；不再向底层 OptionPanel 写任何可见选项。
      return;
    }
    String close = session.localization.text(TerminalLocalization.KEY_CLOSE, "Close");
    options.addOption(close, TradingTerminalSessionController.OPTION_CLOSE);
    dialog.setOptionOnEscape(close, TradingTerminalSessionController.OPTION_CLOSE);
  }

  private void rebuildWorkstation() {
    if (!session.nativeWorkstation || workstationRoot == null) {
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
    if (workstationWorkspace != null && workstationWorkspace != session.navigation.current()) {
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
    session.workstationChartVisible = false;
    session.workstationChartInstrumentId = null;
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
            session.navigation.current() == WorkspaceId.ACCOUNT,
            session.navigation.current() == WorkspaceId.INSTRUMENT
                && session.displaySettings.showParticipantAttribution(),
            shouldShowMarketWatch(session.navigation.current()),
            shouldShowInspector());
    workstationInspectorBounds = shouldShowInspector() ? workstationLayout.ticket() : null;
    workstationHeaderLayout =
        TradingWorkstationHeaderLayoutV1.resolve(
            workstationLayout.header().width(), workstationLayout.header().height());
    workstationWorkspace = session.navigation.current();
    workstationShowMarketWatch = shouldShowMarketWatch(session.navigation.current());
    workstationShowInspector = shouldShowInspector();
    createWorkstationRegions();
    TradingWorkstationLayoutV1.Bounds market = workstationLayout.marketWatch();
    TradingWorkstationLayoutV1.Bounds quote = workstationLayout.quote();
    TradingWorkstationLayoutV1.Bounds chart = workstationLayout.chart();
    beginWorkstationRegion(WorkstationRegionId.HEADER);
    buildWorkstationHeader(width);
    if (workstationShowMarketWatch) {
      beginWorkstationRegion(WorkstationRegionId.MARKET);
      if (session.navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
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
    session.marketRegionRebuildRequested = false;
    beginWorkstationRegion(WorkstationRegionId.QUOTE);
    buildWorkstationQuoteRegion(quote.x(), quote.y(), quote.width(), quote.height());
    if (session.navigation.current() == WorkspaceId.INSTRUMENT) {
      beginWorkstationRegion(WorkstationRegionId.CHART);
      try {
        buildWorkstationPriceChart(chart.x(), chart.y(), chart.width(), chart.height());
      } catch (RuntimeException | LinkageError failure) {
        SectorBourseDiagnosticLog.warnWithReason(
            TradingTerminalSessionController.LOG,
            "SXB-UI-CHART-REGION",
            "price chart build",
            failure);
        session.logUiWarning("price chart region failed; using an empty chart state", failure);
        renderChartRegionFailure(chart);
      }
    } else if (session.navigation.current() == WorkspaceId.MARKETS) {
      beginWorkstationRegion(WorkstationRegionId.CHART);
      buildMarketScreenerView(chart.width(), chart.height());
    } else {
      beginWorkstationRegion(WorkstationRegionId.CHART);
      buildSecondaryWorkspaceContent(
          session.navigation.current(), chart.x(), chart.width(), chart.height());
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
    lastWorkstationDataFingerprint = session.workstationDataFingerprint();
    lastWorkstationDataSnapshot = session.displaySnapshot().orElse(null);
    lastWorkstationSnapshotPresent = session.displaySnapshot().isPresent();
    uiRenderFailureLogged = false;
    applyEntryMainOpacity();
    if (!nativeWorkstationReported) {
      nativeWorkstationReported = true;
      session.logUiDetailed("nativeWorkstationInitialized=" + width + "x" + height);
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
        session.label("sxb.ui.chart.unavailable", "Chart data is unavailable."));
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
    if (!session.exitPlanModalOpen || workstationRoot == null) {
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
    if (!session.companyCatalogMigrationModalOpen || workstationRoot == null) {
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
            session.label("sxb.ui.company_migration.title", "公司身份迁移")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            session.label(
                "sxb.ui.company_migration.subtitle", "核对后才会写入新存档代次；现金、持仓、订单和历史目标身份按同一映射保留。")));
    if (session.companyCatalogMigrationResult != null) {
      addCompanyCatalogMigrationResultBlocks(blocks, session.companyCatalogMigrationResult);
    } else {
      addCompanyCatalogMigrationPreviewBlocks(
          blocks,
          session.companyCatalogMigrationPreview == null
              ? TradingTerminalSessionController.unavailableCompanyCatalogMigrationPreviewView()
              : session.companyCatalogMigrationPreview);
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
            session.label("sxb.ui.company_migration.count_to_migrate", "待迁移公司")
                + " "
                + preview.mappedCompanies()
                + "    "
                + session.label("sxb.ui.company_migration.count_already", "已可移植")
                + " "
                + preview.alreadyCatalogBackedCompanies()
                + "    "
                + session.label("sxb.ui.company_migration.count_independent", "独立市场不变")
                + " "
                + preview.independentMarketCompanies()
                + "    "
                + session.label("sxb.ui.company_migration.count_missing", "缺少目录条目")
                + " "
                + preview.missingCatalogEntries()));
    if (!preview.mappedTargets().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              session.label("sxb.ui.company_migration.targets", "目标公司")));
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
              session.label(
                  ready
                      ? "sxb.ui.company_migration.success_heading"
                      : "sxb.ui.company_migration.runtime_pending_heading",
                  ready ? "迁移已保存" : "迁移已保存，交易服务尚未恢复")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.TEXT,
              session.label(
                  ready
                      ? "sxb.ui.company_migration.success_detail"
                      : "sxb.ui.company_migration.runtime_pending_detail",
                  ready ? "新存档代次已确认；现金、持仓、订单与历史按同一映射保留。" : "新存档代次已确认；请重新打开终端或重新读档后再交易。")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              session.label("sxb.ui.company_migration.migrated_companies", "已迁移公司")
                  + " "
                  + result.migratedCompanies()
                  + "    "
                  + session.label("sxb.ui.company_migration.migrated_instruments", "已重键工具")
                  + " "
                  + result.migratedInstruments()));
      return;
    }
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.WARNING,
            session.label("sxb.ui.company_migration.failure_heading", "迁移未确认")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.WARNING,
            session.companyCatalogMigrationFailureText(result.failure())));
  }

  private TradingFormContentV1.RowBlockV1 companyCatalogMigrationActions() {
    List<TradingFormContentV1.CellV1> cells = new ArrayList<TradingFormContentV1.CellV1>();
    if (session.companyCatalogMigrationResult != null) {
      if (session.companyCatalogMigrationResult.applied()
          && session.companyCatalogMigrationResult.runtimeReady()) {
        cells.add(
            companyCatalogMigrationButtonCell(
                "company-migration-continue",
                session.label("sxb.ui.company_migration.continue", "继续"),
                true,
                true,
                TradingFormContentV1.ToneV1.ACCENT,
                TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_CLOSE));
      } else {
        cells.add(
            companyCatalogMigrationButtonCell(
                "company-migration-refresh",
                session.label("sxb.ui.company_migration.refresh", "重新检查"),
                true,
                false,
                TradingFormContentV1.ToneV1.INFO,
                TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_REFRESH));
        cells.add(
            companyCatalogMigrationButtonCell(
                "company-migration-close",
                session.label("sxb.ui.company_migration.close", "关闭"),
                true,
                false,
                TradingFormContentV1.ToneV1.TEXT,
                TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_CLOSE));
      }
      return TradingFormContentV1.row(
          30, 4, cells.toArray(new TradingFormContentV1.CellV1[cells.size()]));
    }
    CompanyCatalogMigrationUiPort.PreviewV1 preview =
        session.companyCatalogMigrationPreview == null
            ? TradingTerminalSessionController.unavailableCompanyCatalogMigrationPreviewView()
            : session.companyCatalogMigrationPreview;
    boolean ready = preview.state() == CompanyCatalogMigrationUiPort.StateV1.READY;
    cells.add(
        companyCatalogMigrationButtonCell(
            "company-migration-confirm",
            session.label("sxb.ui.company_migration.confirm", "确认迁移"),
            ready,
            ready,
            ready ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
            TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_CONFIRM));
    if (!ready) {
      cells.add(
          companyCatalogMigrationButtonCell(
              "company-migration-refresh",
              session.label("sxb.ui.company_migration.refresh", "重新检查"),
              true,
              false,
              TradingFormContentV1.ToneV1.INFO,
              TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_REFRESH));
    }
    cells.add(
        companyCatalogMigrationButtonCell(
            "company-migration-cancel",
            session.label(
                ready ? "sxb.ui.company_migration.cancel" : "sxb.ui.company_migration.close",
                ready ? "稍后处理" : "关闭"),
            true,
            false,
            TradingFormContentV1.ToneV1.TEXT,
            TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_CLOSE));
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
    String locale = session.localization.requestedLocale();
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
      summary
          .append(session.label("sxb.ui.company_migration.more", "另有"))
          .append(" ")
          .append(remaining);
    }
    return summary.toString();
  }

  private String companyCatalogMigrationPreviewHeadline(
      CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    switch (preview.state()) {
      case READY:
        return session.label("sxb.ui.company_migration.ready_heading", "可确认迁移");
      case BLOCKED:
        switch (preview.blockReason()) {
          case CATALOG_ENTRY_MISSING:
            return session.label("sxb.ui.company_migration.missing_heading", "公司目录缺少条目");
          case SEALED_ARCHIVE:
            return session.label("sxb.ui.company_migration.sealed_heading", "已封存历史阻断迁移");
          case UNSUPPORTED_SOURCE:
          default:
            return session.label("sxb.ui.company_migration.unsupported_heading", "旧档版本不受支持");
        }
      case UNAVAILABLE:
        return session.label("sxb.ui.company_migration.unavailable_heading", "迁移预览暂不可用");
      case NONE:
      default:
        return session.label("sxb.ui.company_migration.none_heading", "无需人工迁移");
    }
  }

  private String companyCatalogMigrationPreviewDetail(
      CompanyCatalogMigrationUiPort.PreviewV1 preview) {
    switch (preview.state()) {
      case READY:
        return session.label(
            "sxb.ui.company_migration.ready_detail", "旧公司身份可映射到可移植目录身份；确认前交易与保存保持不可用。");
      case BLOCKED:
        switch (preview.blockReason()) {
          case CATALOG_ENTRY_MISSING:
            return session.label(
                "sxb.ui.company_migration.missing_detail", "未执行迁移。请启用所需 Mod 或恢复公司目录后重新检查。");
          case SEALED_ARCHIVE:
            return session.label(
                "sxb.ui.company_migration.sealed_detail",
                "该存档已写入 sealed MARKET v5 且仍含旧身份；缺少可重建历史证据时不允许改写。");
          case UNSUPPORTED_SOURCE:
          default:
            return session.label(
                "sxb.ui.company_migration.unsupported_detail", "当前来源版本不在可迁移范围内，未执行任何写入。");
        }
      case UNAVAILABLE:
        return session.label(
            "sxb.ui.company_migration.unavailable_detail", "无法读取当前存档的迁移预览；没有修改存档。请查看诊断日志后重新检查。");
      case NONE:
      default:
        return session.label("sxb.ui.company_migration.none_detail", "当前存档没有需要人工确认的旧公司身份。");
    }
  }

  private TradingFormContentV1 exitPlanFormContent() {
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            session.label("sxb.ui.exit_plan.title", "仓位止盈 / 止损计划")));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            session.label("sxb.ui.exit_plan.subtitle", "计划只在触发后提交退出订单；不会提前卖出持仓。")));
    ExitPlanMode[] modes = {
      ExitPlanMode.TAKE_PROFIT, ExitPlanMode.STOP_LOSS, ExitPlanMode.TRAILING_STOP
    };
    List<TradingFormContentV1.CellV1> modeCells = new ArrayList<TradingFormContentV1.CellV1>();
    for (ExitPlanMode mode : modes) {
      boolean active = mode == session.exitPlanMode;
      modeCells.add(
          TradingFormContentV1.buttonCell(
              new TradingFormContentV1.ActionV1(
                  "exit-plan-mode-" + mode.name(),
                  exitPlanModeText(mode),
                  true,
                  active,
                  active ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
                  () ->
                      buttonPressed(
                          TradingTerminalSessionController.OPTION_EXIT_PLAN_MODE_PREFIX
                              + mode.name())),
              1f,
              72));
    }
    blocks.add(
        TradingFormContentV1.row(32, 4, modeCells.toArray(new TradingFormContentV1.CellV1[0])));
    boolean basisEnabled = session.exitPlanMode != ExitPlanMode.TRAILING_STOP;
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    session.label("sxb.ui.exit_plan.trigger_basis", "触发方式"),
                    0.72f,
                    62,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LONG_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-basis-percent",
                    session.label("sxb.ui.exit_plan.basis.percent", "盈亏 %"),
                    basisEnabled,
                    session.exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT,
                    session.exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.TEXT,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_EXIT_PLAN_BASIS_PREFIX
                                + ExitPlanTriggerBasis.RETURN_PERCENT.name())),
                1f,
                76),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-basis-price",
                    session.label("sxb.ui.exit_plan.basis.price", "绝对价格"),
                    true,
                    session.exitPlanTriggerBasis == ExitPlanTriggerBasis.ABSOLUTE_PRICE,
                    session.exitPlanTriggerBasis == ExitPlanTriggerBasis.ABSOLUTE_PRICE
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.TEXT,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_EXIT_PLAN_BASIS_PREFIX
                                + ExitPlanTriggerBasis.ABSOLUTE_PRICE.name())),
                1f,
                76)));
    boolean percentBasis = session.exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT;
    String exitPlanValueBeforeEdit =
        percentBasis ? session.exitPlanPercentDraft : session.exitPlanPriceDraft;
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    percentBasis
                        ? session.label("sxb.ui.exit_plan.return_percent", "盈亏 %")
                        : session.label("sxb.ui.exit_plan.trigger", "触发价"),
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
                          session.exitPlanPercentDraft = value == null ? "" : value;
                        } else {
                          session.exitPlanPriceDraft = value == null ? "" : value;
                        }
                        session.exitPlanError = null;
                      }

                      @Override
                      public void submitted(String value) {
                        session.commitExitPlanInlineDraft(
                            percentBasis, value, exitPlanValueBeforeEdit);
                      }

                      @Override
                      public void cancelled() {
                        session.cancelInlineDraft(
                            () -> {
                              if (percentBasis) {
                                session.exitPlanPercentDraft = exitPlanValueBeforeEdit;
                              } else {
                                session.exitPlanPriceDraft = exitPlanValueBeforeEdit;
                              }
                              session.exitPlanError = null;
                            });
                      }
                    },
                    StarsectorUiClipboardV1.INSTANCE),
                2.2f,
                100)));
    if (session.exitPlanMode == ExitPlanMode.TRAILING_STOP) {
      int[] presets = {200, 500, 1000};
      List<TradingFormContentV1.CellV1> presetCells = new ArrayList<TradingFormContentV1.CellV1>();
      presetCells.add(
          TradingFormContentV1.textCell(
                  TradingFormContentV1.TextRoleV1.CAPTION,
                  TradingFormContentV1.ToneV1.MUTED,
                  session.label("sxb.ui.exit_plan.distance", "距现价"),
                  0.72f,
                  62,
                  UiTextAlignment.LEFT)
              .withFixedWidth(TradingWorkstationMetricsV1.FORM_LONG_LABEL_WIDTH));
      for (int bps : presets) {
        boolean active = session.exitPlanTrailingDistanceBps == bps;
        presetCells.add(
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-distance-" + bps,
                    (bps / 100) + "%",
                    true,
                    active,
                    active ? TradingFormContentV1.ToneV1.ACCENT : TradingFormContentV1.ToneV1.TEXT,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_EXIT_PLAN_DISTANCE_PREFIX
                                + bps)),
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
                      session.label("sxb.ui.exit_plan.presets", "常用比例"),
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
                        session.setExitPlanPercentBps(value);
                        if (exitPlanPanelView != null
                            && exitPlanPanelView.form().hasTextField("exit-plan-percent-input")) {
                          exitPlanPanelView
                              .form()
                              .textField("exit-plan-percent-input")
                              .setText(session.exitPlanPercentDraft);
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
                session.label("sxb.ui.exit_plan.quantity", "退出比例"),
                0.72f,
                62,
                UiTextAlignment.LEFT),
            TradingFormContentV1.sliderCell(
                new TradingFormContentV1.SliderSpecV1(
                    "exit-plan-ratio-slider",
                    TradingTerminalSessionController.POSITION_CLOSE_MIN_PERCENT,
                    TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT,
                    1,
                    session.exitPlanQuantityPercentage,
                    TradingSliderV1.evenMarkers(
                        TradingTerminalSessionController.POSITION_CLOSE_MIN_PERCENT,
                        TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT,
                        4),
                    TradingFormContentV1.ToneV1.ACCENT,
                    true,
                    (value, committed) -> {
                      session.exitPlanQuantityPercentage = value;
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
                session.label("sxb.ui.orders.time_in_force", "有效期"),
                0.72f,
                62,
                UiTextAlignment.LEFT),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-tif-day",
                    session.label("sxb.ui.ticket.tif.day", "DAY"),
                    true,
                    session.orderTimeInForce == TimeInForce.DAY,
                    session.orderTimeInForce == TimeInForce.DAY
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.TEXT,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_EXIT_PLAN_TIF_DAY)),
                1f,
                56),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-tif-gtc",
                    session.label("sxb.ui.ticket.tif.gtc", "GTC"),
                    true,
                    session.orderTimeInForce == TimeInForce.GTC,
                    session.orderTimeInForce == TimeInForce.GTC
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.TEXT,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_EXIT_PLAN_TIF_GTC)),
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
                    session.label("sxb.ui.exit_plan.oco_unavailable", "止盈 + 止损 OCO：等待原子双订单接口"),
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
            session.label(
                "sxb.ui.exit_plan.oco_reason",
                "OCO 需要两条退出腿共享一次性持仓预占并原子提交；当前 ABI 尚未提供该入口，因此不会用两次普通提交伪造保护。")));
    if (session.exitPlanError != null && !session.exitPlanError.isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.NEGATIVE,
              session.exitPlanError));
    }
    blocks.add(
        TradingFormContentV1.row(
            32,
            5,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-cancel",
                    session.label("sxb.ui.command.cancel", "取消"),
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_EXIT_PLAN_CANCEL)),
                1f,
                80),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "exit-plan-apply",
                    session.label("sxb.ui.exit_plan.apply", "创建自动退出计划"),
                    true,
                    true,
                    TradingFormContentV1.ToneV1.ACCENT,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_EXIT_PLAN_APPLY)),
                1.4f,
                120)));
    return new TradingFormContentV1(blocks);
  }

  private String exitPlanModeText(ExitPlanMode mode) {
    switch (mode) {
      case TAKE_PROFIT:
        return session.label("sxb.ui.exit_plan.mode.take_profit", "固定止盈");
      case STOP_LOSS:
        return session.label("sxb.ui.exit_plan.mode.stop_loss", "固定止损");
      case TRAILING_STOP:
        return session.label("sxb.ui.exit_plan.mode.trailing", "移动止损");
      default:
        throw new AssertionError("unreachable exit plan mode");
    }
  }

  private int currentExitPlanSliderBps() {
    try {
      return Math.max(
          100,
          Math.min(
              20_000,
              TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parsePercentBps(
                  session.exitPlanPercentDraft)));
    } catch (IllegalArgumentException failure) {
      return 100;
    }
  }

  private String exitPlanQuantityText() {
    long quantity =
        TradingTerminalSessionController.closeQuantity(
            session.sellableQuantity(session.runtimeSnapshot).orElse(0L),
            session.exitPlanQuantityPercentage,
            1L);
    return session.exitPlanQuantityPercentage
        + "% / "
        + quantity
        + " "
        + session.label("sxb.ui.position.shares", "股");
  }

  private void updateExitPlanQuantityLabel() {
    if (exitPlanPanelView == null || !exitPlanPanelView.hasText("exit-plan-quantity")) {
      return;
    }
    exitPlanPanelView.text("exit-plan-quantity").setText(exitPlanQuantityText());
  }

  private String exitPlanDescription() {
    if (session.exitPlanTriggerBasis == ExitPlanTriggerBasis.RETURN_PERCENT
        && session.exitPlanMode != ExitPlanMode.TRAILING_STOP) {
      String signedPercent =
          session.exitPlanMode == ExitPlanMode.TAKE_PROFIT
              ? "+" + session.exitPlanPercentDraft + "%"
              : "-" + session.exitPlanPercentDraft + "%";
      return String.format(
          Locale.ROOT,
          session.label("sxb.ui.exit_plan.percent_help", "保证金收益达到 %s（有效杠杆 %sx）时触发；预计触发价为 %s。"),
          signedPercent,
          session.selectedEffectiveLeverage().setScale(2, RoundingMode.HALF_UP).toPlainString(),
          session.exitPlanPriceDraft.isEmpty() ? "-" : session.exitPlanPriceDraft);
    }
    switch (session.exitPlanMode) {
      case TAKE_PROFIT:
        return session.label("sxb.ui.exit_plan.take_profit_help", "标记价达到触发价后，按所选比例提交受保护卖出。");
      case STOP_LOSS:
        return session.label("sxb.ui.exit_plan.stop_loss_help", "标记价跌到触发价后，按所选比例提交受保护卖出。");
      case TRAILING_STOP:
        return String.format(
            Locale.ROOT,
            session.label("sxb.ui.exit_plan.trailing_help", "达到激活价后跟踪有利价格；回撤 %s%% 触发卖出。"),
            session.exitPlanTrailingDistanceBps / 100d);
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
    if (session.numericInputTarget == null || workstationRoot == null) {
      return;
    }
    int panelWidth = NumericInputModalV1.panelWidthFor(rootWidth);
    int panelHeight = NumericInputModalV1.panelHeightFor(rootHeight);
    NumericInputModalV1.Content content =
        new NumericInputModalV1.Content(
            session.numericInputTitle(),
            session.numericInputDraft,
            session.numericInputMode(),
            session.numericInputError == null
                ? session.numericInputPrompt()
                : session.numericInputError,
            session.label(
                "sxb.ui.input.keyboard_hint", "Type to replace · Enter confirm · Esc cancel"),
            session.label("sxb.ui.command.clear", "CLEAR"),
            session.label("sxb.ui.command.cancel", "CANCEL"),
            session.label("sxb.ui.command.submit", "CONFIRM"),
            session::numericInputTextChanged,
            ignored -> session.confirmNumericInput(),
            session::cancelNumericInput);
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
    if (!Objects.equals(session.numericInputDraft, numericInputView.text())) {
      numericInputView.setText(session.numericInputDraft);
    }
    numericInputView.setError(session.numericInputError);
  }

  private boolean canReuseWorkstationShell(float width, float height) {
    if (workstationContent == null
        || workstationRegions.isEmpty()
        || workstationWorkspace != session.navigation.current()
        || workstationShowMarketWatch != shouldShowMarketWatch(session.navigation.current())
        || workstationShowInspector != shouldShowInspector()
        || workstationLayout == null) {
      return false;
    }
    return Math.abs(workstationLayout.header().width() - width) < 1f
        && Math.abs(workstationLayout.header().height() - height) < 1f;
  }

  private boolean shouldShowInspector() {
    return session.workstationInspectorOpen;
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
    session.workstationChartVisible = false;
    session.workstationChartInstrumentId = null;
    if (workstationShowMarketWatch
        && (session.marketRegionRebuildRequested || !updateWorkstationMarketRows())) {
      rebuildWorkstationRegion(WorkstationRegionId.MARKET);
      session.marketRegionRebuildRequested = false;
    }
    refreshWorkstationQuoteRegion();
    if (session.navigation.current() == WorkspaceId.INSTRUMENT) {
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
    } else if (session.navigation.current() == WorkspaceId.MARKETS
        || isSecondaryWorkspace(session.navigation.current())) {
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
      int current = primaryWorkspaceIndex(session.navigation.current());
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
        session.workstationTradingLine(),
        workstationCloseLabel(),
        this::closeWorkstation,
        resolvedNavigation);
  }

  private String workstationCloseLabel() {
    String close =
        session.localization.text(TerminalLocalization.KEY_CLOSE, "Close").toUpperCase(Locale.ROOT);
    return close + "  [ESC]";
  }

  /** 顶部资产摘要只保留玩家决策需要的账户指标。 */
  private String workstationAccountLine() {
    if (!session.displaySnapshot().isPresent()) {
      return session.label(
          "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable.");
    }
    CommittedSnapshotV1 current = session.displaySnapshot().get();
    CashTradingAccountReadViewV1 account = current.account();
    long netAssets = accountNetAssetsMinorUnits(current);
    long frozen = accountFrozenMinorUnits(account);
    return session.label("sxb.ui.account.net_assets", "NET ASSETS")
        + " "
        + (netAssets == Long.MIN_VALUE ? "-" : session.money(netAssets))
        + "   "
        + session.label("sxb.ui.runtime.cash_balance", "Cash balance")
        + " "
        + session.money(account.cashFree().minorUnits())
        + "   "
        + session.label("sxb.ui.runtime.frozen", "Frozen")
        + " "
        + (frozen == Long.MIN_VALUE ? "-" : session.money(frozen));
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
    boolean diagnosticsVisible = session.displaySettings.canNavigateTo(WorkspaceId.DIAGNOSTICS);
    List<TradingNavigationViewV1.Item> primaryItems =
        new ArrayList<TradingNavigationViewV1.Item>(visible.size());
    for (WorkspaceId workspace : visible) {
      primaryItems.add(
          new TradingNavigationViewV1.Item(
              workspace.id(),
              session.workspaceNavigationLabel(workspace),
              true,
              workspace == session.navigation.current(),
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_WORKSPACE_PREFIX + workspace.id())));
    }
    TradingNavigationViewV1.Item diagnosticsItem =
        diagnosticsVisible
            ? new TradingNavigationViewV1.Item(
                WorkspaceId.DIAGNOSTICS.id(),
                session.workspaceNavigationLabel(WorkspaceId.DIAGNOSTICS),
                true,
                session.navigation.current() == WorkspaceId.DIAGNOSTICS,
                () ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_WORKSPACE_PREFIX
                            + WorkspaceId.DIAGNOSTICS.id()))
            : null;
    TradingNavigationViewV1.Item inspectorItem =
        new TradingNavigationViewV1.Item(
            "inspector",
            session.label("sxb.ui.inspector.toggle", "DETAILS")
                + (workstationShowInspector ? "  <" : "  >"),
            true,
            workstationShowInspector,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_TOGGLE_INSPECTOR));
    TradingNavigationViewV1.Item pauseItem =
        new TradingNavigationViewV1.Item(
            "campaign_pause",
            session.campaignTimeControlLabel(),
            true,
            session.campaignTimePaused(),
            () -> buttonPressed(TradingTerminalSessionController.OPTION_TOGGLE_CAMPAIGN_PAUSE));
    sectorBreadthTickerSnapshot = session.displaySnapshot().orElse(null);
    sectorBreadthTickerPages =
        sectorBreadthTickerSnapshot == null
            ? Collections.<String>emptyList()
            : session.sectorBreadthTickerPages(sectorBreadthTickerSnapshot);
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
    CommittedSnapshotV1 current = session.displaySnapshot().orElse(null);
    if (current != sectorBreadthTickerSnapshot) {
      sectorBreadthTickerSnapshot = current;
      sectorBreadthTickerPages =
          current == null
              ? Collections.<String>emptyList()
              : session.sectorBreadthTickerPages(current);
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
            session.companySearchState.query(),
            session.productLabel(
                "sxb.ui.company.search.placeholder",
                "Search company, industry, or faction",
                "搜索公司、行业或势力"),
            session.label("sxb.ui.company.search.apply", "FIND"),
            true,
            this::applyCompanyRailSearch,
            this::companyRailSearchChanged,
            this::companyRailSearchSubmitted,
            this::companyRailSearchCancelled);
    List<CompanyRailContentV1.ActionV1> filters = new ArrayList<CompanyRailContentV1.ActionV1>(3);
    filters.add(
        new CompanyRailContentV1.ActionV1(
            TradingTerminalSessionController.OPTION_COMPANY_FACTION_CYCLE,
            session.companyFactionFilterButtonText(),
            true,
            session.companyFactionFilterId != null,
            session.companyFactionFilterId == null
                ? CompanyRailContentV1.ToneV1.MUTED
                : CompanyRailContentV1.ToneV1.ACCENT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_FACTION_CYCLE)));
    filters.add(
        new CompanyRailContentV1.ActionV1(
            TradingTerminalSessionController.OPTION_COMPANY_INDUSTRY_CYCLE,
            session.companyIndustryFilterButtonText(),
            true,
            session.companyIndustryFilterId != null,
            session.companyIndustryFilterId == null
                ? CompanyRailContentV1.ToneV1.MUTED
                : CompanyRailContentV1.ToneV1.ACCENT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_INDUSTRY_CYCLE)));
    filters.add(
        new CompanyRailContentV1.ActionV1(
            TradingTerminalSessionController.OPTION_COMPANY_STATUS_CYCLE,
            session.companyStatusFilterButtonText(),
            true,
            session.companyStatusFilter != null,
            session.companyStatusFilter == null
                ? CompanyRailContentV1.ToneV1.MUTED
                : CompanyRailContentV1.ToneV1.ACCENT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_STATUS_CYCLE)));
    boolean filtersActive = session.companyFiltersActive();
    CompanyRailContentV1.ActionV1 clearAction =
        filtersActive
            ? new CompanyRailContentV1.ActionV1(
                "company-clear-filters",
                session.label("sxb.ui.market.filter.clear", "CLEAR"),
                true,
                false,
                CompanyRailContentV1.ToneV1.INFO,
                () -> buttonPressed(TradingTerminalSessionController.OPTION_COMPANY_CLEAR_FILTERS))
            : null;
    CompanyRailContentV1.BuilderV1 builder =
        CompanyRailContentV1.builder()
            .title(session.label("sxb.ui.company.list_title", "COMPANIES"))
            .columns(
                session.label("sxb.ui.workstation.name", "NAME"),
                session.label("sxb.ui.company.lifecycle_status", "STATUS"))
            .search(search)
            .filters(filters)
            .clearAction(clearAction);
    Optional<CommittedSnapshotV1> displayed = session.displaySnapshot();
    if (!displayed.isPresent()) {
      return builder
          .countText("0")
          .emptyMessage(
              session.label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."))
          .build();
    }
    CommittedSnapshotV1 current = displayed.get();
    session.ensureSelectedMarket(current);
    List<String> allKeys = session.companySelectionKeys(current);
    if (allKeys.isEmpty()) {
      return builder
          .countText("0")
          .emptyMessage(
              filtersActive
                  ? session.label(
                          "sxb.ui.company.filter.empty",
                          "No companies match the current search and filters.")
                      + " ["
                      + session.companyFilterSummary()
                      + "]"
                  : session.label(
                      "sxb.ui.company.list_empty", "No listed companies are available."))
          .build();
    }
    String activeKey =
        session.selectedCatalogCompanyId == null
            ? session.selectedInstrumentId == null
                ? ""
                : TradingTerminalSessionController.companyInstrumentSelectionKey(
                    session.selectedInstrumentId)
            : TradingTerminalSessionController.companyCatalogSelectionKey(
                session.selectedCatalogCompanyId);
    if (!allKeys.contains(activeKey)) {
      session.selectCompanyListKey(allKeys.get(0));
    }
    int pageCapacity = CompanyRailViewV1.rowCapacity(viewHeight, filtersActive);
    int pageCount = marketPageCount(allKeys, pageCapacity);
    session.companyListPage = Math.max(0, Math.min(session.companyListPage, pageCount - 1));
    List<String> visibleKeys =
        new ArrayList<String>(
            TradingListWindowV1.page(allKeys, session.companyListPage, Math.max(1, pageCapacity)));
    CompanyRailContentV1.PagerV1 pager = null;
    if (pageCount > 1) {
      pager =
          new CompanyRailContentV1.PagerV1(
              (session.companyListPage + 1) + "/" + pageCount,
              session.companyListPage > 0,
              session.companyListPage + 1 < pageCount,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_PREVIOUS_PAGE),
              () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_NEXT_PAGE));
    }
    List<CompanyRailContentV1.RowV1> rows =
        new ArrayList<CompanyRailContentV1.RowV1>(visibleKeys.size());
    for (String selectionKey : visibleKeys) {
      String name = companySelectionDisplayName(selectionKey);
      String status = session.companySelectionStatusText(selectionKey);
      if (name.isEmpty() || status.isEmpty()) {
        continue;
      }
      rows.add(
          new CompanyRailContentV1.RowV1(
              selectionKey,
              name,
              status,
              companySelectionStatusTone(selectionKey),
              TradingTerminalSessionController.companySelectionIsActive(
                  selectionKey, session.selectedInstrumentId, session.selectedCatalogCompanyId),
              companySelectionActivation(selectionKey)));
    }
    return builder
        .countText(Integer.toString(allKeys.size()))
        .pager(pager)
        .rows(rows)
        .emptyMessage(
            filtersActive
                ? session.label(
                        "sxb.ui.company.filter.empty",
                        "No companies match the current search and filters.")
                    + " ["
                    + session.companyFilterSummary()
                    + "]"
                : session.label("sxb.ui.company.list_empty", "No listed companies are available."))
        .build();
  }

  /** 搜索、筛选与翻页在同一个搜索框和 fixed row pool 上原地更新，不重建整个工作区。 */
  private boolean refreshCompanyRailContentInPlace() {
    if (companyRailUiRoot == null
        || companyRailView == null
        || session.navigation.current() != WorkspaceId.COMPANY_RESEARCH
        || workstationLayout == null) {
      return false;
    }
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    int viewHeight = Math.max(1, Math.round(marketBounds.height()));
    String beforeInstrument = session.selectedInstrumentId;
    String beforeCatalog = session.selectedCatalogCompanyId;
    if (!companyRailView.updateContent(buildCompanyRailContent(viewHeight))) {
      return false;
    }
    syncCompanyRailFocusTargets();
    companyRailLayoutDirty = true;
    if (!Objects.equals(beforeInstrument, session.selectedInstrumentId)
        || !Objects.equals(beforeCatalog, session.selectedCatalogCompanyId)) {
      refreshWorkstationQuoteRegion();
      rebuildWorkstationRegion(WorkstationRegionId.CHART);
      rebuildWorkstationRegion(WorkstationRegionId.TICKET);
    }
    lastWorkstationDataFingerprint = session.workstationDataFingerprint();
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
      return session.instrumentDisplayName(key.substring("instrument:".length()));
    }
    String companyId = key.substring("catalog:".length());
    return session
        .companyCatalog
        .findByCompanyId(companyId)
        .map(
            entry ->
                session.catalogCompanyDisplayName(entry, session.localization.requestedLocale()))
        .orElse("");
  }

  private Runnable companySelectionActivation(String key) {
    if (key.startsWith("instrument:")) {
      String instrumentId = key.substring("instrument:".length());
      return () ->
          buttonPressed(
              TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId);
    }
    String companyId = key.substring("catalog:".length());
    return () ->
        buttonPressed(
            TradingTerminalSessionController.OPTION_SELECT_CATALOG_COMPANY_PREFIX + companyId);
  }

  private CompanyRailContentV1.ToneV1 companySelectionStatusTone(String key) {
    if (key.startsWith("instrument:")) {
      CompanyLifecycleStateV1 state =
          session.companyForInstrumentPresentation(key.substring("instrument:".length()));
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
    Optional<CompanyCatalogEntryV1> entry = session.companyCatalog.findByCompanyId(companyId);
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
    if (session.navigation.current() != WorkspaceId.COMPANY_RESEARCH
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

  private void buildWorkstationMarketList(float x, float y, float width, float height) {
    if (!TradingTerminalSessionController.isAssetFilterVisible(session.assetFilter)) {
      session.assetFilter = AssetFilter.STOCKS;
    }
    if (session.assetFilter != AssetFilter.FUTURES) {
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
        session.label("sxb.ui.workstation.market_watch", "MARKET WATCH"),
        WORKSTATION_TEXT,
        true);
    float tabGap = 1f;
    int visibleFilterCount = 0;
    for (AssetFilter filter : AssetFilter.values()) {
      if (TradingTerminalSessionController.isAssetFilterVisible(filter)) {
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
      if (!TradingTerminalSessionController.isAssetFilterVisible(filter)) {
        continue;
      }
      addWorkstationButtonAt(
          tabX,
          y + 24f,
          tabWidth,
          18f,
          session.assetFilterText(filter),
          TradingTerminalSessionController.OPTION_ASSET_FILTER_PREFIX + filter.name(),
          session.assetFilter == filter ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
          session.assetFilter == filter ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
          true);
      tabX += tabWidth + tabGap;
    }
    boolean screensMarkets = session.navigation.current() == WorkspaceId.MARKETS;
    if (!screensMarkets && session.assetFilter != AssetFilter.FUTURES) {
      float controlsY = y + 45f;
      float controlGap = 3f;
      float availableWidth = WorkstationTextBudgetV1.availableWidth(width, 12f);
      String changeLabel = session.marketSortText(MarketSort.CHANGE);
      String marketCapLabel = session.marketSortText(MarketSort.MARKET_CAP);
      String factionLabel = session.productLabel("sxb.ui.market.filter.faction", "Faction", "势力");
      String periodLabel =
          session.marketPerformancePeriodText(session.marketPerformancePeriod) + " >";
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
        session.logUiWarning("market control row below minimum width", null);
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
            index == 0 && session.marketSort == MarketSort.CHANGE
                    || index == 1 && session.marketSort == MarketSort.MARKET_CAP
                    || index == 2 && session.marketGroupByFaction
                    || index == 3
                ? WORKSTATION_ACCENT
                : WORKSTATION_MUTED,
            index == 0 && session.marketSort == MarketSort.CHANGE
                    || index == 1 && session.marketSort == MarketSort.MARKET_CAP
                    || index == 2 && session.marketGroupByFaction
                    || index == 3
                ? WORKSTATION_PANEL_ALT
                : WORKSTATION_PANEL,
            true);
      }
    }
    if (session.assetFilter == AssetFilter.FUTURES) {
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
        session.label("sxb.ui.workstation.name", "NAME"),
        WORKSTATION_MUTED);
    addWorkstationPassiveTextAt(
        rowX + headerColumns.changeLeft(),
        listHeaderY,
        Math.max(1f, headerColumns.changeWidth() - 2f),
        18f,
        session.marketPerformancePeriodText(session.marketPerformancePeriod),
        WORKSTATION_MUTED);
    if (!session.displaySnapshot().isPresent()) {
      addWorkstationTextAt(
          x,
          listRowsY + 2f,
          Math.max(100f, width - 12f),
          18f,
          session.label(
              "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_MUTED,
          false);
      return;
    }
    CommittedSnapshotV1 current = session.displaySnapshot().get();
    session.ensureSelectedMarket(current);
    workstationMarketUniverse =
        Collections.unmodifiableSet(new TreeSet<String>(current.markets().keySet()));
    workstationPositionUniverse = TradingTerminalSessionController.heldInstrumentIds(current);
    List<String> allIds = session.marketIdsForWatchlist(current);
    int pageCapacity = marketRowCapacity(height + (screensMarkets ? 20f : 0f));
    int pageCount = marketPageCount(allIds, pageCapacity);
    session.marketPage = Math.max(0, Math.min(session.marketPage, pageCount - 1));
    List<String> visibleIds =
        new ArrayList<String>(
            TradingListWindowV1.page(allIds, session.marketPage, Math.max(1, pageCapacity)));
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
          session.marketPage > 0 ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
          session.marketPage > 0 ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
          session.marketPage > 0);
      addWorkstationTextAt(
          pageControlX + 25f,
          y,
          44f,
          18f,
          (session.marketPage + 1) + "/" + pageCount,
          WORKSTATION_MUTED,
          false);
      addWorkstationButtonAt(
          pageControlX + 75f,
          y,
          22f,
          18f,
          ">",
          TradingTerminalSessionController.OPTION_MARKET_NEXT_PAGE,
          session.marketPage + 1 < pageCount ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
          session.marketPage + 1 < pageCount ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
          session.marketPage + 1 < pageCount);
    }
    if (visibleIds.isEmpty()) {
      addWorkstationTextAt(
          x,
          listRowsY + 2f,
          Math.max(100f, width - 12f),
          18f,
          session.assetFilterEmptyText(),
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
              session.marketWatchNameText(instrumentId), Math.max(1f, columns.nameWidth() - 4f));
      String change =
          markets.shortenString(
              session.marketWatchChangeText(current, instrumentId, market),
              Math.max(1f, columns.changeWidth() - 2f));
      if (name == null || name.isEmpty()) {
        name = session.marketWatchNameText(instrumentId);
      }
      if (change == null || change.isEmpty()) {
        change = "-";
      }
      Color rowColor =
          instrumentId.equals(session.selectedInstrumentId)
              ? WORKSTATION_ACCENT
              : marketChangeColor(current, instrumentId, market);
      boolean watched = session.watchlistInstrumentIds.contains(instrumentId);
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
              () -> session.toggleWatchlistInstrument(instrumentId)));
      ButtonAPI button =
          addWorkstationListRowButtonAt(
              x + 22f,
              listRowsY + rowIndex * 22f,
              rowWidth,
              21f,
              "",
              TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId,
              rowColor,
              instrumentId.equals(session.selectedInstrumentId),
              rowIndex);
      button.setChecked(instrumentId.equals(session.selectedInstrumentId));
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
    if (session.assetFilterSlideFrom != null) {
      int previous = marketRailFilterIndex(session.assetFilterSlideFrom);
      int current = marketRailFilterIndex(session.assetFilter);
      if (previous >= 0 && current >= 0 && previous != current) {
        marketRailView.setTabSelectionSlide(previous, session.assetFilterSlideStartNanos);
      }
      session.assetFilterSlideFrom = null;
      session.assetFilterSlideStartNanos = Long.MIN_VALUE;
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
      String optionId = TradingTerminalSessionController.OPTION_ASSET_FILTER_PREFIX + filter.name();
      tabs.add(
          marketRailAction(
              optionId, session.assetFilterText(filter), session.assetFilter == filter));
    }
    boolean controlsVisible = session.navigation.current() != WorkspaceId.MARKETS;
    List<MarketRailContentV1.ActionV1> controls = new ArrayList<MarketRailContentV1.ActionV1>();
    if (controlsVisible) {
      controls.add(
          marketRailAction(
              TradingTerminalSessionController.OPTION_MARKET_SORT_CHANGE,
              session.marketSortText(MarketSort.CHANGE),
              session.marketSort == MarketSort.CHANGE));
      controls.add(
          marketRailAction(
              TradingTerminalSessionController.OPTION_MARKET_SORT_MARKET_CAP,
              session.marketSortText(MarketSort.MARKET_CAP),
              session.marketSort == MarketSort.MARKET_CAP));
      controls.add(
          marketRailAction(
              TradingTerminalSessionController.OPTION_MARKET_GROUP_FACTION,
              session.productLabel("sxb.ui.market.filter.faction", "Faction", "势力"),
              session.marketGroupByFaction));
      controls.add(
          marketRailAction(
              TradingTerminalSessionController.OPTION_MARKET_PERIOD_CYCLE,
              session.marketPerformancePeriodText(session.marketPerformancePeriod) + " >",
              true));
    }
    MarketRailContentV1.BuilderV1 builder =
        MarketRailContentV1.builder()
            .title(session.label("sxb.ui.workstation.market_watch", "MARKET WATCH"))
            .columns(
                session.label("sxb.ui.workstation.name", "NAME"),
                session.label("sxb.ui.workstation.last", "LAST"),
                session.marketPerformancePeriodText(session.marketPerformancePeriod))
            .tabs(tabs)
            .controls(controls)
            .emptyMessage(session.assetFilterEmptyText());
    Optional<CommittedSnapshotV1> displayed = session.displaySnapshot();
    if (!displayed.isPresent()) {
      return builder
          .countText("0")
          .emptyMessage(
              session.label(
                  "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."))
          .build();
    }
    CommittedSnapshotV1 current = displayed.get();
    session.ensureSelectedMarket(current);
    List<String> allIds = session.marketIdsForWatchlist(current);
    TradingWorkstationLayoutV1.Bounds marketBounds = workstationLayout.marketWatch();
    int viewHeight = Math.max(1, Math.round(marketBounds.height()));
    int pageCapacity = Math.max(1, MarketRailViewV1.rowCapacity(viewHeight, controlsVisible));
    int pageCount = marketPageCount(allIds, pageCapacity);
    session.marketPage = Math.max(0, Math.min(session.marketPage, pageCount - 1));
    List<String> visibleIds =
        new ArrayList<String>(
            TradingListWindowV1.page(allIds, session.marketPage, Math.max(1, pageCapacity)));
    MarketRailContentV1.PagerV1 pager = null;
    if (pageCount > 1) {
      pager =
          new MarketRailContentV1.PagerV1(
              (session.marketPage + 1) + "/" + pageCount,
              session.marketPage > 0,
              session.marketPage + 1 < pageCount,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_PREVIOUS_PAGE),
              () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_NEXT_PAGE));
    }
    List<MarketRailContentV1.RowV1> rows =
        new ArrayList<MarketRailContentV1.RowV1>(visibleIds.size());
    for (String instrumentId : visibleIds) {
      FillStagedCommitMarketStateV1 market = current.markets().get(instrumentId);
      if (market == null) {
        continue;
      }
      String changeText = session.marketWatchChangeText(current, instrumentId, market);
      if (changeText == null || changeText.isEmpty()) {
        changeText = "-";
      }
      boolean selected = instrumentId.equals(session.selectedInstrumentId);
      MarketRailContentV1.ToneV1 tone = marketRailTone(current, instrumentId, market);
      rows.add(
          new MarketRailContentV1.RowV1(
              instrumentId,
              session.instrumentDisplayName(instrumentId),
              TradingTerminalSessionController.priceText(market.snapshot().cleanMark()),
              marketRailMetaText(instrumentId),
              changeText,
              tone,
              session.productLabel("sxb.ui.asset.stock", "Stock", "股票"),
              MarketRailContentV1.ToneV1.ACCENT,
              selected,
              session.watchlistInstrumentIds.contains(instrumentId),
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId),
              () -> session.toggleWatchlistInstrument(instrumentId)));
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
    ViewV1 summary = session.marketReturnSummary(snapshot, instrumentId, market);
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
    CompanyLifecycleStateV1 company = session.companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return "";
    }
    String factionId = company.identity().factionId();
    String faction = session.factionDisplayName(factionId);
    if (faction == null || faction.trim().isEmpty() || faction.trim().equals(factionId)) {
      faction = "";
    }
    String ticker = "";
    Optional<CompanyCatalogEntryV1> entry =
        session.companyCatalog.findByCompanyId(company.identity().companyId());
    if (!entry.isPresent()) {
      String categoryId = CompanyCategoryResolverV1.resolve(company.identity().normalizedSector());
      entry = session.companyCatalog.findByFactionCategory(factionId, categoryId);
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
    return TradingTerminalSessionController.isAssetFilterVisible(filter)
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
        session.displaySnapshot().isPresent()
            ? marketScreenerContent(session.displaySnapshot().get(), viewWidth, viewHeight)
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
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(current);
    if (!selected.isPresent()) {
      return readOnlyUnavailableContent(
          session.label("sxb.ui.order.no_market", "No committed market is available."));
    }
    FillStagedCommitMarketStateV1 market = selected.get();
    String instrumentId = market.snapshot().instrumentId();
    ViewV1 sessionReturn = session.currentSessionReturnSummary(current, instrumentId, market);
    ViewV1 period = session.marketReturnSummary(current, instrumentId, market);
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session.label("sxb.ui.market.inspector.title", "市场信息")));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.FOCUS,
            session.instrumentDisplayName(instrumentId)));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session.instrumentBusinessTitle(instrumentId)));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            TradingTerminalSessionController.marketReturnContentTone(sessionReturn),
            TradingTerminalSessionController.priceText(market.snapshot().cleanMark())));
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            TradingTerminalSessionController.marketReturnContentTone(sessionReturn),
            session.label("sxb.ui.market.today_change", "今日")
                + " "
                + session.marketReturnText(sessionReturn)
                + "   "
                + session.marketPerformancePeriodText(session.marketPerformancePeriod)
                + " "
                + session.marketReturnText(period)));
    String spreadText = "-";
    try {
      spreadText =
          TradingTerminalSessionController.priceDeltaText(
              Math.subtractExact(market.snapshot().ask().raw(), market.snapshot().bid().raw()));
    } catch (ArithmeticException ignored) {
      spreadText = "-";
    }
    blocks.add(
        ReadOnlyDataContentV1.text(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            session.label("sxb.ui.market.bid", "买价")
                + " "
                + TradingTerminalSessionController.priceText(market.snapshot().bid())
                + "   "
                + session.label("sxb.ui.market.ask", "卖价")
                + " "
                + TradingTerminalSessionController.priceText(market.snapshot().ask())
                + "   "
                + session.label("sxb.ui.market.spread", "价差")
                + " "
                + spreadText));
    CompanyLifecycleStateV1 company = session.companyForInstrumentPresentation(instrumentId);
    if (company != null) {
      blocks.add(
          ReadOnlyDataContentV1.text(
              ReadOnlyDataContentV1.TextRoleV1.CAPTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session.label("sxb.ui.company.market_cap", "市值")
                  + " "
                  + session.companyMarketCapText(instrumentId, market)
                  + "   "
                  + session.label("sxb.ui.company.covered_markets", "覆盖市场")
                  + " "
                  + company.coveredMarketIds().size()
                  + "   "
                  + session.label("sxb.ui.company.last_observation", "最近观察")
                  + " "
                  + (company.lastValidObservationGameDay() < 0L
                      ? session.label("sxb.ui.company.not_available", "暂无")
                      : session.label("sxb.ui.company.observation_day", "观察日")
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
            session.label("sxb.ui.company.position_units", "当前持仓")
                + " "
                + (units == Long.MIN_VALUE ? "-" : units)
                + "   "
                + session.label("sxb.ui.company.active_orders", "活动委托")
                + " "
                + activeOrders
                + "   "
                + session.label("sxb.ui.company.market_status", "市场状态")
                + " "
                + session.instrumentStatusText(market.instrumentStatus())));
    List<ReadOnlyDataContentV1.ActionV1> actions = new ArrayList<ReadOnlyDataContentV1.ActionV1>();
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "market-enter-trade",
            session.label("sxb.ui.market.enter_trade", "进入交易"),
            true,
            false,
            () ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId)));
    actions.add(
        new ReadOnlyDataContentV1.ActionV1(
            "market-watchlist",
            session.watchlistInstrumentIds.contains(instrumentId)
                ? session.label("sxb.ui.watchlist.remove", "移除自选")
                : session.label("sxb.ui.watchlist.add", "加入自选"),
            true,
            false,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_WATCHLIST_TOGGLE)));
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
    List<String> universe = session.sortedMarketIdsForActiveFilter(snapshot);
    List<MarketSectorAggregate> sectorAggregates =
        session.marketSectorAggregates(snapshot, universe);
    List<String> screened = session.marketScreenerFilteredIds(universe);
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
      ViewV1 summary = session.marketReturnSummary(snapshot, instrumentId, market);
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
    lead.append(screened.size())
        .append(" ")
        .append(session.label("sxb.ui.runtime.markets", "上市公司"));
    if (session.marketSectorFilter != null) {
      lead.append("   ")
          .append(session.label("sxb.ui.market.sector_filter", "行业筛选"))
          .append(": ")
          .append(session.marketSectorDisplayName(session.marketSectorFilter));
    }
    lead.append("   ")
        .append(session.label("sxb.ui.market.advancing", "上涨"))
        .append(" ")
        .append(advancing)
        .append("   ")
        .append(session.label("sxb.ui.market.declining", "下跌"))
        .append(" ")
        .append(declining)
        .append("   ")
        .append(session.label("sxb.ui.market.unchanged", "平盘"))
        .append(" ")
        .append(unchanged)
        .append("   ")
        .append(session.label("sxb.ui.market.pending_history", "待历史"))
        .append(" ")
        .append(pending);
    if (failed > 0) {
      lead.append("   ")
          .append(session.label("sxb.ui.market.history_failed", "读取失败"))
          .append(" ")
          .append(failed);
    }
    StringBuilder detail = new StringBuilder();
    detail
        .append(session.label("sxb.ui.market.period_summary", "观察周期"))
        .append(" ")
        .append(session.marketPerformancePeriodText(session.marketPerformancePeriod))
        .append("   ")
        .append(session.label("sxb.ui.market.sector_breadth", "板块表现"));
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
      detail.append("  ").append(session.label("sxb.ui.market.sector_history_pending", "板块历史仍在积累"));
    }
    List<MarketScreenerContentV1.ActionV1> toolbar =
        new ArrayList<MarketScreenerContentV1.ActionV1>();
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-sort-change",
            session.marketSortText(MarketSort.CHANGE),
            true,
            session.marketSort == MarketSort.CHANGE,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SORT_CHANGE)));
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-sort-cap",
            session.marketSortText(MarketSort.MARKET_CAP),
            true,
            session.marketSort == MarketSort.MARKET_CAP,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SORT_MARKET_CAP)));
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-group-faction",
            session.productLabel("sxb.ui.market.filter.faction", "Faction", "势力"),
            true,
            session.marketGroupByFaction,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_GROUP_FACTION)));
    toolbar.add(
        new MarketScreenerContentV1.ActionV1(
            "market-period",
            session.marketPerformancePeriodText(session.marketPerformancePeriod) + " >",
            true,
            false,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_PERIOD_CYCLE)));
    if (session.marketSectorFilter != null) {
      toolbar.add(
          new MarketScreenerContentV1.ActionV1(
              "market-clear-sector",
              session.label("sxb.ui.market.clear_sector", "清除行业")
                  + " · "
                  + session.marketSectorDisplayName(session.marketSectorFilter),
              true,
              false,
              () ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_MARKET_SCREENER_CLEAR_SECTOR)));
    }
    List<MarketScreenerContentV1.ColumnV1> columns =
        session.marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST
            ? marketScreenerListColumns()
            : marketSectorRankingColumns();
    List<MarketScreenerContentV1.RowV1> rows;
    List<MarketScreenerContentV1.HeatmapTileV1> tiles = Collections.emptyList();
    MarketScreenerContentV1.PagerV1 pager = null;
    String listTitle =
        session.label("sxb.ui.market.list_title", "行情列表")
            + " · "
            + session.marketPerformancePeriodText(session.marketPerformancePeriod);
    String heatmapTitle =
        session.label("sxb.ui.market.heatmap_title", "板块热度")
            + " · "
            + session.marketPerformancePeriodText(session.marketPerformancePeriod);
    if (session.marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST) {
      int pageSize = MarketScreenerViewV1.listPageCapacity(viewHeight);
      int pageCount =
          Math.max(1, (screened.size() + Math.max(1, pageSize) - 1) / Math.max(1, pageSize));
      session.marketScreenerPage = Math.max(0, Math.min(session.marketScreenerPage, pageCount - 1));
      List<String> pageIds =
          new ArrayList<String>(
              TradingListWindowV1.page(
                  screened, session.marketScreenerPage, Math.max(1, pageSize)));
      rows = session.marketScreenerRows(snapshot, pageIds);
      if (pageCount > 1) {
        pager =
            new MarketScreenerContentV1.PagerV1(
                session.label("sxb.ui.market.page", "页")
                    + " "
                    + (session.marketScreenerPage + 1)
                    + "/"
                    + pageCount,
                "<",
                ">",
                session.marketScreenerPage > 0,
                session.marketScreenerPage + 1 < pageCount,
                () ->
                    buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SCREENER_PREVIOUS),
                () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SCREENER_NEXT));
      }
    } else {
      int pageSize = MarketScreenerViewV1.heatmapPageCapacity(viewWidth, viewHeight);
      int pageCount =
          Math.max(
              1, (sectorAggregates.size() + Math.max(1, pageSize) - 1) / Math.max(1, pageSize));
      session.marketScreenerPage = Math.max(0, Math.min(session.marketScreenerPage, pageCount - 1));
      int from = Math.min(sectorAggregates.size(), session.marketScreenerPage * pageSize);
      int to = Math.min(sectorAggregates.size(), from + pageSize);
      List<MarketSectorAggregate> pageSectors = sectorAggregates.subList(from, to);
      tiles = session.marketSectorHeatTiles(pageSectors);
      rows = session.marketSectorRankingRows(pageSectors);
      if (pageCount > 1) {
        pager =
            new MarketScreenerContentV1.PagerV1(
                session.label("sxb.ui.market.sector_page", "板块页")
                    + " "
                    + (session.marketScreenerPage + 1)
                    + "/"
                    + pageCount,
                "<",
                ">",
                session.marketScreenerPage > 0,
                session.marketScreenerPage + 1 < pageCount,
                () ->
                    buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SCREENER_PREVIOUS),
                () -> buttonPressed(TradingTerminalSessionController.OPTION_MARKET_SCREENER_NEXT));
      }
    }
    String emptyMessage =
        screened.isEmpty()
            ? session.assetFilterEmptyText()
            : session.label("sxb.ui.market.sector_empty", "当前行业筛选没有可比较的公司。");
    return MarketScreenerContentV1.builder(
            session.label("sxb.ui.market.view.list", "列表"),
            session.label("sxb.ui.market.view.heatmap", "板块热度"))
        .selectedView(session.marketScreenerMode, this::selectMarketScreenerView)
        .toolbar(toolbar)
        .summary(lead.toString(), detail.toString())
        .list(
            session.marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
                ? session.label("sxb.ui.market.sector_ranking", "板块排行")
                : listTitle,
            columns,
            rows,
            session.marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
                ? (session.marketSectorFilter == null ? "" : "sector:" + session.marketSectorFilter)
                : (session.selectedInstrumentId == null ? "" : session.selectedInstrumentId),
            session.marketScreenerMode == MarketScreenerContentV1.ViewV1.HEATMAP
                ? (row, index) ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_MARKET_SCREENER_SECTOR_PREFIX
                            + row.rowId().substring("sector:".length()))
                : (row, index) ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_MARKET_SCREENER_SELECT_PREFIX
                            + row.rowId()))
        .heatmap(
            heatmapTitle,
            tiles,
            sectorId ->
                buttonPressed(
                    TradingTerminalSessionController.OPTION_MARKET_SCREENER_SECTOR_PREFIX
                        + sectorId))
        .pager(pager)
        .emptyMessage(emptyMessage)
        .footnote(session.label("sxb.ui.market.selection_hint", "选择公司只更新右侧详情；进入交易后才会打开下单票据。"))
        .build();
  }

  private MarketScreenerContentV1 unavailableMarketScreenerContent() {
    return MarketScreenerContentV1.builder(
            session.label("sxb.ui.market.view.list", "列表"),
            session.label("sxb.ui.market.view.heatmap", "板块热度"))
        .selectedView(session.marketScreenerMode, this::selectMarketScreenerView)
        .summary(
            session.label(
                "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
            "")
        .list(
            session.label("sxb.ui.market.list_title", "行情列表"),
            session.marketScreenerMode == MarketScreenerContentV1.ViewV1.LIST
                ? marketScreenerListColumns()
                : marketSectorRankingColumns(),
            Collections.emptyList(),
            "",
            null)
        .heatmap(
            session.label("sxb.ui.market.heatmap_title", "板块热度"), Collections.emptyList(), null)
        .emptyMessage(
            session.label(
                "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."))
        .build();
  }

  private void selectMarketScreenerView(int index) {
    MarketScreenerContentV1.ViewV1 requested =
        index == 0 ? MarketScreenerContentV1.ViewV1.LIST : MarketScreenerContentV1.ViewV1.HEATMAP;
    if (requested != session.marketScreenerMode) {
      buttonPressed(
          TradingTerminalSessionController.OPTION_MARKET_SCREENER_VIEW_PREFIX + requested.name());
    }
  }

  private void shiftMarketScreenerPage(int delta) {
    if (!session.nativeWorkstation
        || workstationLayout == null
        || !session.displaySnapshot().isPresent()) {
      return;
    }
    CommittedSnapshotV1 snapshot = session.displaySnapshot().get();
    int pageCount =
        session.marketScreenerPageCount(
            snapshot,
            Math.round(workstationLayout.chart().width()),
            Math.round(workstationLayout.chart().height()));
    int next = Math.max(0, Math.min(pageCount - 1, session.marketScreenerPage + delta));
    if (next == session.marketScreenerPage) {
      return;
    }
    session.marketScreenerPage = next;
    renderLocal();
  }

  private List<MarketScreenerContentV1.ColumnV1> marketScreenerListColumns() {
    return Arrays.asList(
        new MarketScreenerContentV1.ColumnV1(
            session.label("sxb.ui.market.column.company", "公司"), 0.30f, 150, UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            session.label("sxb.ui.market.column.sector", "行业"), 0.14f, 84, UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            session.label("sxb.ui.market.column.last", "最新价"), 0.11f, 68, UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            session.label("sxb.ui.market.column.period", "周期涨跌"), 0.14f, 86, UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            session.label("sxb.ui.market.column.size", "资产规模"), 0.14f, 90, UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            session.label("sxb.ui.market.column.status", "状态"), 0.17f, 100, UiTextAlignment.LEFT));
  }

  private List<MarketScreenerContentV1.ColumnV1> marketSectorRankingColumns() {
    return Arrays.asList(
        new MarketScreenerContentV1.ColumnV1(
            session.label("sxb.ui.market.column.sector", "行业"), 0.26f, 120, UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            session.label("sxb.ui.market.column.period", "周期涨跌"), 0.16f, 86, UiTextAlignment.RIGHT),
        new MarketScreenerContentV1.ColumnV1(
            session.label("sxb.ui.market.column.breadth", "涨 / 跌 / 平"),
            0.22f,
            110,
            UiTextAlignment.LEFT),
        new MarketScreenerContentV1.ColumnV1(
            session.label("sxb.ui.market.column.leader", "领涨公司"),
            0.36f,
            190,
            UiTextAlignment.LEFT));
  }

  /** 构建真实商品报价列表；商品页不显示成交量或伪可交易状态。 */
  private void buildCommodityMarketRows(
      TooltipMakerAPI markets, float x, float y, float width, float height) {
    addWorkstationTextAt(
        x,
        y,
        Math.max(100f, width - 12f),
        18f,
        session.productLabel("sxb.ui.commodity.list.title", "COMMODITIES", "商品"),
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
            session.productLabel("sxb.ui.commodity.column.name", "NAME", "名称"),
            session.productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK"),
            session.productLabel("sxb.ui.commodity.column.bid", "BID", "买价"),
            session.productLabel("sxb.ui.commodity.column.ask", "ASK", "卖价"),
            session.productLabel("sxb.ui.commodity.mid", "MID", "中间价"),
            session.productLabel("sxb.ui.commodity.column.markets", "MKTS", "市场")),
        WORKSTATION_MUTED,
        false);
    if (!session.productQuoteProvider.isPresent()) {
      addWorkstationTextAt(
          x,
          y + 44f,
          Math.max(100f, width - 12f),
          18f,
          session.productLabel(
              "sxb.ui.commodity.provider_unavailable",
              "Commodity quote provider is unavailable.",
              "商品报价接口不可用。"),
          WORKSTATION_MUTED,
          false);
      return;
    }
    if (!session.productQuoteView.isPresent()) {
      addWorkstationTextAt(
          x,
          y + 44f,
          Math.max(100f, width - 12f),
          18f,
          session.productQuoteReadError == null
              ? session.productLabel(
                  "sxb.ui.commodity.collecting",
                  "Collecting real commodity quotes. No synthetic rows are shown.",
                  "正在收集真实商品报价，不显示合成数据。")
              : session.productLabel(
                  "sxb.ui.commodity.unavailable",
                  "Commodity quotes are unavailable. Use Refresh to retry.",
                  "商品报价暂不可用，可使用刷新重试。"),
          WORKSTATION_MUTED,
          false);
      return;
    }
    List<ProductQuoteUiProvider.ProductQuoteV1> quotes =
        TradingTerminalSessionController.limited(
            session.productQuoteView.get().quotes(), marketRowCapacity(height - 42f));
    if (quotes.isEmpty()) {
      addWorkstationTextAt(
          x,
          y + 44f,
          Math.max(100f, width - 12f),
          18f,
          session.productLabel(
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
      String row = session.commodityMarketRowText(quote);
      ButtonAPI button =
          addWorkstationButtonAt(
              x,
              y + 44f + rowIndex * 22f,
              WorkstationTextBudgetV1.availableWidth(width, 12f),
              21f,
              row,
              TradingTerminalSessionController.OPTION_SELECT_COMMODITY_PREFIX + key.optionToken(),
              session.selectedCommodityKey != null && session.selectedCommodityKey.equals(key)
                  ? WORKSTATION_ACCENT
                  : WORKSTATION_TEXT,
              session.selectedCommodityKey != null && session.selectedCommodityKey.equals(key)
                  ? WORKSTATION_PANEL_ALT
                  : WORKSTATION_PANEL,
              true);
      button.setChecked(
          session.selectedCommodityKey != null && session.selectedCommodityKey.equals(key));
      button.setQuickMode(true);
      workstationMarketButtons.put(identity, button);
      workstationMarketButtonTexts.put(identity, row);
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
    if (isSecondaryWorkspace(session.navigation.current())) {
      buildSecondaryWorkspaceHeader(session.navigation.current(), x, y, width, height);
    } else if (session.navigation.current() == WorkspaceId.MARKETS) {
      buildMarketWorkspaceHeader(x, y, width, height);
    } else {
      buildWorkstationCenter(x, y, width, height);
    }
  }

  private boolean usesRetainedStockContextHeader() {
    if (isSecondaryWorkspace(session.navigation.current())) {
      return true;
    }
    return !session.isCommodityDetailActive() && !session.isCommodityWorkspaceActive();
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
    WorkspaceId workspace = session.navigation.current();
    CommittedSnapshotV1 current = session.displaySnapshot().orElse(null);
    if (current == null) {
      CompanyCatalogMigrationUiPort.PreviewV1 migrationPreview =
          session.companyCatalogMigrationPreview;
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
                        TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_REVIEW,
                        companyCatalogMigrationActionLabel(),
                        true,
                        false,
                        companyCatalogMigrationHeaderTone(migrationPreview),
                        () ->
                            buttonPressed(
                                TradingTerminalSessionController
                                    .OPTION_COMPANY_MIGRATION_REVIEW))));
      }
      return applyContextHeaderFeedback(
          ContextHeaderContentV1.builder()
              .leading(contextHeaderTitle(workspace), ContextHeaderContentV1.ToneV1.ACCENT)
              .detail(
                  session.label(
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
                    session.label(
                        "sxb.ui.runtime.unavailable",
                        "The trading service is temporarily unavailable."),
                    ContextHeaderContentV1.ToneV1.MUTED));
    }
  }

  private CompanyCatalogMigrationUiPort.PreviewV1 effectiveCompanyCatalogMigrationPreview() {
    return session.companyCatalogMigrationPreview == null
        ? TradingTerminalSessionController.unavailableCompanyCatalogMigrationPreviewView()
        : session.companyCatalogMigrationPreview;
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
        return session.label("sxb.ui.company_migration.action_confirm", "复核并确认");
      case BLOCKED:
        return session.label("sxb.ui.company_migration.action_blocked", "查看迁移阻断");
      case UNAVAILABLE:
        return session.label("sxb.ui.company_migration.action_retry", "重试迁移检查");
      case NONE:
      default:
        return session.label("sxb.ui.company_migration.action_review", "公司身份迁移");
    }
  }

  private ContextHeaderContentV1 applyContextHeaderFeedback(
      ContextHeaderContentV1.BuilderV1 builder) {
    if (session.feedback != null && !session.feedback.isEmpty()) {
      builder.detailRight(
          contextHeaderCopy(session.feedback, 220),
          session.feedbackError
              ? ContextHeaderContentV1.ToneV1.WARNING
              : ContextHeaderContentV1.ToneV1.POSITIVE);
    }
    return builder.build();
  }

  private ContextHeaderContentV1.BuilderV1 instrumentContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    session.ensureSelectedMarket(snapshot);
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return ContextHeaderContentV1.builder()
          .leading(contextHeaderTitle(WorkspaceId.INSTRUMENT), ContextHeaderContentV1.ToneV1.ACCENT)
          .detail(
              session.label("sxb.ui.order.no_market", "No committed market is available."),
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
                + TradingTerminalSessionController.priceDeltaText(delta)
                + "  "
                + TradingTerminalSessionController.priceChangePercent(
                    previous.get(), market.snapshot().cleanMark());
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
    String positionLine = session.label("sxb.ui.company.position_units", "Position") + " " + units;
    if (units > 0L) {
      BigDecimal average =
          cost.divide(BigDecimal.valueOf(units), Money.DECIMAL_SCALE, RoundingMode.HALF_UP);
      positionLine +=
          "   "
              + session.label("sxb.ui.workstation.average_cost", "Average cost")
              + " "
              + average.stripTrailingZeros().toPlainString();
    }
    String riskLine =
        session.label("sxb.ui.runtime.risk", "Risk") + " " + session.riskStateText(snapshot);
    if (snapshot.riskResult().isPresent()
        && snapshot.riskResult().get().snapshot().isPresent()
        && snapshot.riskResult().get().snapshot().get().marginRatioPpm().isPresent()) {
      riskLine +=
          "   "
              + session.label("sxb.ui.runtime.margin_ratio", "Margin ratio")
              + " "
              + BigDecimal.valueOf(
                      snapshot.riskResult().get().snapshot().get().marginRatioPpm().getAsLong(), 4)
                  .stripTrailingZeros()
                  .toPlainString()
              + "%";
    }
    String watchlistLabel =
        session.selectedInstrumentId != null
                && session.watchlistInstrumentIds.contains(session.selectedInstrumentId)
            ? session.label("sxb.ui.watchlist.remove", "Remove watchlist")
            : session.label("sxb.ui.watchlist.add", "Add watchlist");
    ContextHeaderContentV1.BuilderV1 builder =
        ContextHeaderContentV1.builder()
            .leading(
                contextHeaderCopy(session.instrumentBusinessTitle(instrumentId), 240),
                ContextHeaderContentV1.ToneV1.ACCENT)
            .trailing(
                TradingTerminalSessionController.priceText(market.snapshot().cleanMark()),
                changeText,
                contextHeaderToneForColor(directionColor(delta)))
            .detail(
                session.label("sxb.ui.runtime.bid", "BID")
                    + " "
                    + TradingTerminalSessionController.priceText(market.snapshot().bid())
                    + "   "
                    + session.label("sxb.ui.runtime.ask", "ASK")
                    + " "
                    + TradingTerminalSessionController.priceText(market.snapshot().ask())
                    + "   "
                    + session.label("sxb.ui.runtime.spread", "SPREAD")
                    + " "
                    + TradingTerminalSessionController.rawPriceText(
                        Math.max(0L, market.snapshot().ask().raw() - market.snapshot().bid().raw()))
                    + "   "
                    + session.label("sxb.ui.runtime.cash_balance", "Cash balance")
                    + " "
                    + session.money(snapshot.account().cashFree().minorUnits()),
                ContextHeaderContentV1.ToneV1.MUTED)
            .detailRight(
                contextHeaderCopy(positionLine + "   " + riskLine, 256),
                units > 0L ? ContextHeaderContentV1.ToneV1.ACCENT : contextHeaderRiskTone(snapshot))
            .action(
                new ContextHeaderContentV1.ActionV1(
                    "context-watchlist-toggle",
                    watchlistLabel,
                    session.selectedInstrumentId != null,
                    false,
                    ContextHeaderContentV1.ToneV1.INFO,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_WATCHLIST_TOGGLE)));
    return builder;
  }

  private ContextHeaderContentV1.BuilderV1 marketContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    List<String> ids = session.sortedMarketIdsForActiveFilter(snapshot);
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
      ViewV1 summary = session.marketReturnSummary(snapshot, instrumentId, market);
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
            bestName = session.instrumentDisplayName(instrumentId);
            bestReturn = summary;
          }
          if (changePpm < worstPpm) {
            worstPpm = changePpm;
            worstName = session.instrumentDisplayName(instrumentId);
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
            + session.label("sxb.ui.market.advancing", "Advancing")
            + " / "
            + declining
            + " "
            + session.label("sxb.ui.market.declining", "Declining")
            + " / "
            + unchanged
            + " "
            + session.label("sxb.ui.market.unchanged", "Unchanged")
            + "   "
            + session.label("sxb.ui.market.pending_history", "Pending history")
            + " "
            + pending
            + (failed > 0
                ? "   "
                    + session.label("sxb.ui.market.history_failed", "History failed")
                    + " "
                    + failed
                : "");
    StringBuilder sectorSummary = new StringBuilder();
    int shownSectors = 0;
    for (MarketSectorAggregate aggregate : session.marketSectorAggregates(snapshot, ids)) {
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
            : session.label("sxb.ui.market.leader_gain", "Leader")
                + " "
                + bestName
                + " "
                + session.marketReturnText(bestReturn)
                + (worstName.isEmpty() || worstReturn == null
                    ? ""
                    : "   "
                        + session.label("sxb.ui.market.leader_loss", "Laggard")
                        + " "
                        + worstName
                        + " "
                        + session.marketReturnText(worstReturn));
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.MARKETS), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            ids.size() + " " + session.label("sxb.ui.market.listed_companies", "listed companies"),
            breadth,
            ContextHeaderContentV1.ToneV1.INFO)
        .detail(
            session.label("sxb.ui.market.period_summary", "Period")
                + " "
                + session.marketPerformancePeriodText(session.marketPerformancePeriod)
                + "   "
                + session.label("sxb.ui.market.sector_breadth", "Sector performance")
                + " "
                + (sectorSummary.length() == 0
                    ? session.label(
                        "sxb.ui.market.sector_history_pending",
                        "Sector history is still being collected")
                    : sectorSummary.toString()),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(right, ContextHeaderContentV1.ToneV1.INFO);
  }

  private ContextHeaderContentV1.BuilderV1 ordersContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    String riskLine =
        session.label("sxb.ui.runtime.risk", "RISK") + " " + session.riskStateText(snapshot);
    if (session.terminalOrderHistory) {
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
      appendCount(summary, session.orderStatusText(OrderStatus.COMPLETED), completed);
      appendCount(summary, session.orderStatusText(OrderStatus.CANCELLED), cancelled);
      appendCount(summary, session.orderStatusText(OrderStatus.EXPIRED), expired);
      appendCount(summary, session.orderStatusText(OrderStatus.REJECTED), rejected);
      return ContextHeaderContentV1.builder()
          .leading(contextHeaderTitle(WorkspaceId.ORDERS), ContextHeaderContentV1.ToneV1.ACCENT)
          .trailing(
              snapshot.terminalOrders().size()
                  + " "
                  + session.label("sxb.ui.orders.history_orders", "historical orders"),
              summary.toString(),
              ContextHeaderContentV1.ToneV1.INFO)
          .detail(
              session.label(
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
                + session.label("sxb.ui.orders.active_orders", "working orders"),
            snapshot.terminalOrders().size()
                + " "
                + session.label("sxb.ui.orders.history_orders", "historical orders"),
            ContextHeaderContentV1.ToneV1.INFO)
        .detail(
            session.label("sxb.ui.ticket.buy", "BUY")
                + " "
                + buys
                + "   "
                + session.label("sxb.ui.ticket.sell", "SELL")
                + " "
                + sells
                + "   "
                + session.label("sxb.ui.runtime.reserved", "RESERVED")
                + " "
                + session.money(snapshot.account().orderReserved().minorUnits())
                + "   "
                + session.label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session.money(snapshot.account().cashFree().minorUnits()),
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
            session.label("sxb.ui.account.net_assets", "Net assets")
                + " "
                + (netAssets == Long.MIN_VALUE ? "-" : session.money(netAssets)),
            session.label("sxb.ui.runtime.available_to_withdraw", "Withdrawable")
                + " "
                + session.money(snapshot.availableToWithdrawMinorUnits()),
            ContextHeaderContentV1.ToneV1.ACCENT)
        .detail(
            session.label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session.money(account.cashFree().minorUnits())
                + "   "
                + session.label("sxb.ui.runtime.reserved", "RESERVED")
                + " "
                + session.money(account.orderReserved().minorUnits())
                + "   "
                + session.label("sxb.ui.runtime.position_value", "POSITION VALUE")
                + " "
                + session.money(snapshot.positionValueMinorUnits()),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            session.label("sxb.ui.runtime.risk", "Risk")
                + " "
                + session.riskStateText(snapshot)
                + "   "
                + session.label("sxb.ui.runtime.margin_ratio", "Margin ratio")
                + " "
                + (snapshot.riskResult().flatMap(result -> result.snapshot()).isPresent()
                    ? session.marginRatioText(snapshot.riskResult().get().snapshot().get())
                    : "-"),
            contextHeaderRiskTone(snapshot));
  }

  private ContextHeaderContentV1.BuilderV1 companyContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    Optional<CompanyCatalogEntryV1> catalogCompany = session.selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      CompanyCatalogEntryV1 entry = catalogCompany.get();
      return ContextHeaderContentV1.builder()
          .leading(
              contextHeaderCopy(
                  session.label("sxb.ui.context.company_research", "Company research")
                      + " · "
                      + session.catalogCompanyDisplayName(
                          entry, session.localization.requestedLocale()),
                  240),
              ContextHeaderContentV1.ToneV1.ACCENT)
          .trailing(
              session.catalogCompanyShortStatusText(entry),
              session.label("sxb.ui.company.not_listed_short", "No listed instrument in this save"),
              ContextHeaderContentV1.ToneV1.INFO)
          .detail(
              session.productLabel("sxb.ui.company.faction", "Faction", "势力")
                  + " "
                  + session.factionDisplayName(entry.factionId())
                  + "   "
                  + session.productLabel("sxb.ui.company.industry", "Industry", "行业")
                  + " "
                  + session.companyCategoryDisplayName(entry.categoryId())
                  + "   "
                  + session.label("sxb.ui.company.catalog_state", "Catalog state")
                  + " "
                  + session.catalogCompanyStatusText(entry),
              ContextHeaderContentV1.ToneV1.MUTED);
    }
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return ContextHeaderContentV1.builder()
          .leading(
              contextHeaderTitle(WorkspaceId.COMPANY_RESEARCH),
              ContextHeaderContentV1.ToneV1.ACCENT)
          .detail(
              session.label("sxb.ui.company.not_available", "No listed company is selected."),
              ContextHeaderContentV1.ToneV1.MUTED);
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = session.companyForInstrumentPresentation(instrumentId);
    ViewV1 sessionReturn =
        session.currentSessionReturnSummary(snapshot, instrumentId, selected.get());
    return ContextHeaderContentV1.builder()
        .leading(
            contextHeaderCopy(
                session.label("sxb.ui.context.company_research", "Company research")
                    + " · "
                    + session.instrumentDisplayName(instrumentId),
                240),
            ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            session.label("sxb.ui.workstation.last", "LAST")
                + " "
                + TradingTerminalSessionController.priceText(selected.get().snapshot().cleanMark()),
            session.marketReturnText(sessionReturn),
            contextHeaderToneForColor(marketChangeColor(snapshot, instrumentId, selected.get())))
        .detail(
            company == null
                ? session.label("sxb.ui.company.not_available", "Company identity is unavailable.")
                : session.label("sxb.ui.company.faction", "Faction")
                    + " "
                    + session.factionDisplayName(company.identity().factionId())
                    + "   "
                    + session.label("sxb.ui.company.industry", "Industry")
                    + " "
                    + session.sectorDisplayName(company.identity().normalizedSector())
                    + "   "
                    + session.label("sxb.ui.company.lifecycle_status", "Status")
                    + " "
                    + session.companyLifecycleText(company.instrumentLifecycle())
                    + "   "
                    + session.label("sxb.ui.company.observation_windows", "Observation periods")
                    + " "
                    + company.validObservationWindows()
                    + "   "
                    + session.label("sxb.ui.company.covered_markets", "Covered markets")
                    + " "
                    + company.coveredMarketIds().size(),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            company == null
                ? ""
                : session.label("sxb.ui.company.coverage", "Data coverage")
                    + " "
                    + BigDecimal.valueOf(company.coverage().ppm(), 4)
                        .stripTrailingZeros()
                        .toPlainString()
                    + "%",
            ContextHeaderContentV1.ToneV1.INFO);
  }

  private ContextHeaderContentV1.BuilderV1 diagnosticsContextHeaderContent(
      CommittedSnapshotV1 snapshot) {
    PersistenceStatusSummaryV1 status = session.safePersistenceStatus();
    boolean saveReady = status.writeAllowed() && status.writePipelineEnabled();
    return ContextHeaderContentV1.builder()
        .leading(contextHeaderTitle(WorkspaceId.DIAGNOSTICS), ContextHeaderContentV1.ToneV1.ACCENT)
        .trailing(
            session.label(
                status.writeAllowed()
                    ? "sxb.ui.diagnostic.overall.ok"
                    : "sxb.ui.diagnostic.overall.blocked",
                status.writeAllowed() ? "SYSTEM HEALTHY" : "SYSTEM BLOCKED"),
            session.label(
                saveReady ? "sxb.ui.status.save_ready" : "sxb.ui.status.save_blocked",
                saveReady ? "Save ready · writer enabled" : "Save read-only · writer disabled"),
            saveReady
                ? ContextHeaderContentV1.ToneV1.SUCCESS
                : ContextHeaderContentV1.ToneV1.CRITICAL)
        .detail(
            snapshot.markets().size()
                + " "
                + session.label("sxb.ui.market.listed_companies", "listed companies")
                + "   "
                + snapshot.activeOrders().size()
                + " "
                + session.label("sxb.ui.orders.active_orders", "working orders")
                + "   "
                + session.label("sxb.ui.runtime.positions", "POSITIONS")
                + " "
                + snapshot.positionLots().size()
                + "   "
                + session.label("sxb.ui.runtime.risk", "RISK")
                + " "
                + session.riskStateText(snapshot),
            ContextHeaderContentV1.ToneV1.MUTED)
        .detailRight(
            session.label("sxb.ui.diagnostic.export_ready", "Logs and export ready"),
            ContextHeaderContentV1.ToneV1.INFO);
  }

  private String contextHeaderTitle(WorkspaceId workspace) {
    WorkspaceId canonical = WorkspaceId.canonicalForNavigation(workspace);
    switch (canonical) {
      case INSTRUMENT:
        return session.label("sxb.ui.nav.instrument_short", "Trading");
      case MARKETS:
        return session.label("sxb.ui.context.markets", "Market overview");
      case ORDERS:
        return session.label("sxb.ui.context.orders", "Order management");
      case ACCOUNT:
        return session.label("sxb.ui.nav.accounts_risk", "Portfolio & risk");
      case COMPANY_RESEARCH:
        return session.label("sxb.ui.context.company_research", "Company research");
      case DIAGNOSTICS:
        return session.label("sxb.ui.context.diagnostics", "System diagnostics");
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

  private ContextHeaderContentV1.ToneV1 contextHeaderToneForColor(Color color) {
    if (color == null) {
      return ContextHeaderContentV1.ToneV1.TEXT;
    }
    if (Color.GREEN.equals(color)
        || session.directionUp.equals(color)
        || session.directionBuy.equals(color)) {
      return ContextHeaderContentV1.ToneV1.POSITIVE;
    }
    if (Color.RED.equals(color)
        || session.directionDown.equals(color)
        || session.directionSell.equals(color)) {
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
    if (session.isCommodityDetailActive() && session.navigation.current() != WorkspaceId.MARKETS) {
      renderWorkstationCommodityQuote(center, width);
      return;
    }
    if (session.isCommodityWorkspaceActive()) {
      renderWorkstationCommoditySummary(center, width);
      return;
    }
    if (!session.displaySnapshot().isPresent()) {
      center.addPara(
          session.label(
              "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          8f);
      return;
    }
    CommittedSnapshotV1 current = session.displaySnapshot().get();
    session.ensureSelectedMarket(current);
    switch (session.navigation.current()) {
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
                + session.navigation.current());
      default:
        throw new IllegalStateException("unsupported workspace: " + session.navigation.current());
    }
  }

  /** 市场工作区顶部只显示当前筛选和范围，完整市场表由下方主内容承载。 */
  private void buildMarketWorkspaceHeader(float x, float y, float width, float height) {
    TooltipMakerAPI ui = addWorkstationElement(x, y, width, height, false, false);
    ui.setParaSmallOrbitron();
    addFittedPara(
        ui,
        session.label("sxb.ui.nav.markets", "MARKET SCREENER").toUpperCase(Locale.ROOT),
        WORKSTATION_MUTED,
        0f);
    ui.setParaFontDefault();
    if (session.displaySnapshot().isPresent()) {
      List<String> ids = session.sortedMarketIdsForActiveFilter(session.displaySnapshot().get());
      addFittedPara(
          ui,
          ids.size()
              + " "
              + session.label("sxb.ui.runtime.markets", "listed instruments")
              + "   "
              + session.marketSortText(session.marketSort)
              + (session.marketGroupByFaction
                  ? " / " + session.productLabel("sxb.ui.market.filter.faction", "Faction", "势力")
                  : "")
              + "   "
              + session.marketPerformancePeriodText(session.marketPerformancePeriod)
              + "   "
              + session.assetFilterText(session.assetFilter),
          WORKSTATION_INFO,
          3f);
    } else {
      addFittedPara(
          ui,
          session.label(
              "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          4f);
    }
    addWorkstationFeedback(ui);
  }

  /** 非交易工作区顶部摘要只显示该页面最关键的状态，不再复用通用交易票据。 */
  private void buildSecondaryWorkspaceHeader(
      WorkspaceId workspace, float x, float y, float width, float height) {
    TooltipMakerAPI ui = addWorkstationElement(x, y, width, height, false, false);
    if (!session.displaySnapshot().isPresent()) {
      ui.setParaSmallOrbitron();
      addFittedPara(
          ui,
          session.workspaceNavigationLabel(workspace).toUpperCase(Locale.ROOT),
          WORKSTATION_MUTED,
          0f);
      ui.setParaFontDefault();
      addFittedPara(
          ui,
          session.label(
              "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          4f);
      addWorkstationFeedback(ui);
      return;
    }
    CommittedSnapshotV1 current = session.displaySnapshot().get();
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
      session.ensureCompanyResearchSelection();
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
      CommittedSnapshotV1 current = session.displaySnapshot().orElse(null);
      ReadOnlyDataContentV1 content;
      if (current == null) {
        content =
            readOnlyUnavailableContent(
                session.label(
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
    if (session.feedback != null && !session.feedback.isEmpty()) {
      addFittedPara(
          ui,
          session.feedback,
          session.feedbackError ? WORKSTATION_ACCENT : session.directionBuy,
          4f);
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
        session.label("sxb.ui.nav.orders", "ORDER MANAGEMENT").toUpperCase(Locale.ROOT)
            + "  |  "
            + snapshot.activeOrders().size()
            + " "
            + session.label("sxb.ui.orders.active_count", "active")
            + "   "
            + snapshot.terminalOrders().size()
            + " "
            + session.label("sxb.ui.orders.history", "history")
            + "   "
            + session.label("sxb.ui.ticket.buy", "BUY")
            + " "
            + buys
            + "   "
            + session.label("sxb.ui.ticket.sell", "SELL")
            + " "
            + sells
            + "   "
            + snapshot.account().recentFills().size()
            + " "
            + session.label("sxb.ui.orders.fills", "fills"),
        WORKSTATION_INFO,
        2f);
    addFittedPara(
        ui,
        session.label("sxb.ui.runtime.reserved", "RESERVED")
            + " "
            + session.money(snapshot.account().orderReserved().minorUnits())
            + "   "
            + session.label("sxb.ui.runtime.cash_balance", "Cash balance")
            + " "
            + session.money(snapshot.account().cashFree().minorUnits())
            + "   "
            + session.label("sxb.ui.runtime.risk", "RISK")
            + " "
            + session.riskStateText(snapshot),
        riskStateColor(snapshot),
        2f);
  }

  private void renderAccountHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    CashTradingAccountReadViewV1 account = snapshot.account();
    long netAssets = accountNetAssetsMinorUnits(snapshot);
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        session.label("sxb.ui.nav.account", "PORTFOLIO & RISK").toUpperCase(Locale.ROOT)
            + "  |  "
            + session.label("sxb.ui.account.net_assets", "NET ASSETS")
            + "  "
            + (netAssets == Long.MIN_VALUE ? "-" : session.money(netAssets)),
        WORKSTATION_ACCENT,
        0f);
    addFittedPara(
        ui,
        session.label("sxb.ui.runtime.cash_balance", "Cash balance")
            + " "
            + session.money(account.cashFree().minorUnits())
            + "   "
            + session.label("sxb.ui.runtime.reserved", "RESERVED")
            + " "
            + session.money(account.orderReserved().minorUnits())
            + "   "
            + session.label("sxb.ui.runtime.position_value", "POSITION VALUE")
            + " "
            + session.money(snapshot.positionValueMinorUnits())
            + "   "
            + session.label("sxb.ui.runtime.available_to_withdraw", "WITHDRAWABLE")
            + " "
            + session.money(snapshot.availableToWithdrawMinorUnits())
            + "   "
            + session.label("sxb.ui.account.positions", "POSITIONS")
            + " "
            + snapshot.positionLots().size()
            + "   "
            + session.label("sxb.ui.orders.section", "WORKING ORDERS")
            + " "
            + snapshot.activeOrders().size()
            + "   "
            + session.label("sxb.ui.risk.dashboard", "RISK")
            + " "
            + session.riskStateText(snapshot),
        WORKSTATION_TEXT,
        2f);
  }

  private void renderCompanyHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    ui.setParaFontDefault();
    Optional<CompanyCatalogEntryV1> catalogCompany = session.selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      renderCatalogCompanyHeader(ui, catalogCompany.get());
      return;
    }
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(snapshot);
    if (!selected.isPresent()) {
      addFittedPara(
          ui,
          session.label("sxb.ui.company.not_available", "No listed company is selected."),
          WORKSTATION_ACCENT,
          4f);
      return;
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = session.companyForInstrumentPresentation(instrumentId);
    addFittedPara(
        ui,
        session
                .label("sxb.ui.context.company_research", "COMPANY RESEARCH")
                .toUpperCase(Locale.ROOT)
            + "  |  "
            + session.instrumentDisplayName(instrumentId),
        WORKSTATION_ACCENT,
        0f);
    ViewV1 sessionReturn =
        session.currentSessionReturnSummary(snapshot, instrumentId, selected.get());
    ViewV1 periodReturn = session.marketReturnSummary(snapshot, instrumentId, selected.get());
    addFittedPara(
        ui,
        session.label("sxb.ui.workstation.last", "LAST")
            + " "
            + TradingTerminalSessionController.priceText(selected.get().snapshot().cleanMark())
            + "   "
            + session.label("sxb.ui.company.session_change", "SESSION")
            + " "
            + session.marketReturnText(sessionReturn)
            + "   "
            + session.marketPerformancePeriodText(session.marketPerformancePeriod)
            + " "
            + session.marketReturnText(periodReturn)
            + "   "
            + session.label("sxb.ui.runtime.bid", "BID")
            + " "
            + TradingTerminalSessionController.priceText(selected.get().snapshot().bid())
            + "   "
            + session.label("sxb.ui.runtime.ask", "ASK")
            + " "
            + TradingTerminalSessionController.priceText(selected.get().snapshot().ask())
            + (company == null
                ? "   "
                    + session.label(
                        "sxb.ui.company.not_available", "Company identity is unavailable.")
                : "   "
                    + session.label("sxb.ui.company.faction", "FACTION")
                    + " "
                    + session.factionDisplayName(company.identity().factionId())
                    + "   "
                    + session.label("sxb.ui.company.industry", "INDUSTRY")
                    + " "
                    + session.sectorDisplayName(company.identity().normalizedSector())
                    + "   "
                    + session.label("sxb.ui.company.lifecycle_status", "STATUS")
                    + " "
                    + session.companyLifecycleText(company.instrumentLifecycle())),
        marketChangeColor(snapshot, instrumentId, selected.get()),
        2f);
  }

  private void renderCatalogCompanyHeader(TooltipMakerAPI ui, CompanyCatalogEntryV1 entry) {
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        session
                .label("sxb.ui.context.company_research", "COMPANY RESEARCH")
                .toUpperCase(Locale.ROOT)
            + "  |  "
            + session.catalogCompanyDisplayName(entry, session.localization.requestedLocale()),
        WORKSTATION_ACCENT,
        0f);
    addFittedPara(
        ui,
        session.productLabel("sxb.ui.company.faction", "FACTION", "势力")
            + " "
            + session.factionDisplayName(entry.factionId())
            + "   "
            + session.productLabel("sxb.ui.company.industry", "INDUSTRY", "行业")
            + " "
            + session.companyCategoryDisplayName(entry.categoryId())
            + "   "
            + session.productLabel("sxb.ui.company.lifecycle_status", "STATUS", "状态")
            + " "
            + session.catalogCompanyStatusText(entry),
        WORKSTATION_INFO,
        2f);
  }

  private void renderDiagnosticsHeader(TooltipMakerAPI ui, CommittedSnapshotV1 snapshot) {
    PersistenceStatusSummaryV1 status = session.safePersistenceStatus();
    ui.setParaSmallOrbitron();
    addFittedPara(
        ui,
        session.label("sxb.ui.nav.diagnostics", "SYSTEM DIAGNOSTICS").toUpperCase(Locale.ROOT),
        WORKSTATION_MUTED,
        0f);
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        session.label(
                status.writeAllowed()
                    ? "sxb.ui.diagnostic.overall.ok"
                    : "sxb.ui.diagnostic.overall.blocked",
                status.writeAllowed() ? "SYSTEM HEALTHY" : "SYSTEM BLOCKED")
            + " "
            + session.label("sxb.ui.runtime.generation", "GEN")
            + " "
            + TradingTerminalSessionController.shortId(
                snapshot.observation().generationId().value())
            + "   "
            + session.label("sxb.ui.runtime.markets", "MARKETS")
            + " "
            + snapshot.markets().size()
            + "   "
            + session.label("sxb.ui.orders.section", "ORDERS")
            + " "
            + snapshot.activeOrders().size()
            + "   "
            + session.label("sxb.ui.runtime.positions", "POSITIONS")
            + " "
            + snapshot.positionLots().size(),
        status.writeAllowed() ? WORKSTATION_INFO : WORKSTATION_ACCENT,
        2f);
  }

  private CompanyResearchContentV1 companyResearchContent(
      CommittedSnapshotV1 snapshot, int viewportHeight) {
    Optional<CompanyCatalogEntryV1> catalogCompany = session.selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      return catalogCompanyContent(catalogCompany.get());
    }
    if (snapshot == null) {
      return companyUnavailableContent(
          session.label(
              "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."));
    }
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return companyUnavailableContent(
          session.label("sxb.ui.company.not_available", "No company is available."));
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 state = session.companyForInstrumentPresentation(instrumentId);
    if (state == null) {
      return companyUnavailableContent(
          session.label("sxb.ui.company.not_available", "Company identity is unavailable."));
    }
    switch (session.companyResearchSection) {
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
            session.label(
                "sxb.ui.company.section_unavailable",
                "No committed evidence is available for this section."));
    }
  }

  private CompanyResearchContentV1 catalogCompanyContent(CompanyCatalogEntryV1 entry) {
    List<CompanyResearchContentV1.BlockV1> blocks =
        new ArrayList<CompanyResearchContentV1.BlockV1>();
    if (session.companyResearchSection != CompanyResearchSectionV1.OVERVIEW) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.SECTION,
              CompanyResearchContentV1.ToneV1.MUTED,
              session
                  .label(
                      session.companyResearchSection.labelKey(),
                      companyResearchSectionFallback(session.companyResearchSection))
                  .toUpperCase(Locale.ROOT)));
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.MUTED,
              session.label(
                  "sxb.ui.company.section_unavailable",
                  "No committed evidence is available for this section.")));
      return companyResearchContent(blocks, null);
    }
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session
                .productLabel("sxb.ui.company.catalog_profile", "CATALOG COMPANY PROFILE", "目录公司档案")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            session.productLabel("sxb.ui.company.structure", "STRUCTURE", "结构")
                + " "
                + session.productLabel(
                    "sxb.ui.company.catalog_candidate", "CATALOG CANDIDATE", "目录候选")
                + "   "
                + session.productLabel("sxb.ui.company.listed", "LISTING", "上市状态")
                + " "
                + session.catalogCompanyShortStatusText(entry)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.TEXT,
            session.productLabel("sxb.ui.company.faction", "FACTION", "势力")
                + " "
                + session.factionDisplayName(entry.factionId())
                + "   "
                + session.productLabel("sxb.ui.company.industry", "INDUSTRY", "行业")
                + " "
                + session.companyCategoryDisplayName(entry.categoryId())
                + "   "
                + session.productLabel("sxb.ui.company.catalog_state", "CATALOG STATE", "目录状态")
                + " "
                + session.catalogCompanyStatusText(entry)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session
                .label("sxb.ui.company.industry_supply", "INDUSTRY & PRIMARY SUPPLY")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.MUTED,
            session.label(
                "sxb.ui.company.supply_catalog_unavailable",
                "No live operating market exists in this save, so supplied goods cannot be resolved.")));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.MUTED,
            session.productLabel(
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
            session
                .label("sxb.ui.company.profile", "COMPANY FUNDAMENTALS")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            session.label("sxb.ui.company.structure", "STRUCTURE")
                + " "
                + session.companyStructureText(state.identity().aggregationKind())
                + "   "
                + session.label("sxb.ui.company.listed", "LISTING")
                + " "
                + (state.listed()
                    ? session.label("sxb.ui.company.listed_active", "ACTIVE")
                    : session.label("sxb.ui.company.listed_inactive", "NOT LISTED"))
                + "   "
                + session.label("sxb.ui.company.observation_windows", "VALID WINDOWS")
                + " "
                + state.validObservationWindows()
                + "   "
                + session.label("sxb.ui.company.coverage", "COVERAGE")
                + " "
                + BigDecimal.valueOf(state.coverage().ppm(), 4).stripTrailingZeros().toPlainString()
                + "%"));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session
                .label("sxb.ui.company.operating_metrics", "OPERATING METRICS")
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
            session
                .label(
                    "sxb.ui.company.current_drivers_title", "CURRENT OPERATING & VALUATION SIGNALS")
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
            session.label(
                "sxb.ui.company.signal_balance_note",
                "Events use weighted pressure and valuation uses a 5 percent daily fundamental pull; "
                    + "operating result is already in the reference price.")));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session
                .label("sxb.ui.company.industry_supply", "INDUSTRY & PRIMARY SUPPLY")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            session.companyIndustrySupplyText(state, market.snapshot().instrumentId(), 8)));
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
            session
                .label("sxb.ui.company.covered_markets", "MARKET FOOTPRINT")
                .toUpperCase(Locale.ROOT)));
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
            session.label("sxb.ui.company.news_title", "PUBLIC NEWS").toUpperCase(Locale.ROOT)));
    if (feed.rows().isEmpty()) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.CAPTION,
              CompanyResearchContentV1.ToneV1.MUTED,
              session.label("sxb.ui.company.news_empty", "No recent public company news.")));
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
                    + session.label("sxb.ui.company.news_more", "more")
                    + "   "
                    + session.label("sxb.ui.company.tab.news", "News")));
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
            session
                .label(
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
            session
                .label(
                    "sxb.ui.company.current_drivers_title", "CURRENT OPERATING & VALUATION SIGNALS")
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
            session
                .label("sxb.ui.company.industry_supply", "INDUSTRY & PRIMARY SUPPLY")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            session.companyIndustrySupplyText(state, instrumentId, 12)));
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
            session
                .label("sxb.ui.company.covered_markets", "MARKET FOOTPRINT")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.BODY,
            CompanyResearchContentV1.ToneV1.INFO,
            companyMarketFootprintText(state, 8)));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session.label(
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
            session
                .label(CompanyResearchSectionV1.FINANCIALS.labelKey(), "Financials")
                .toUpperCase(Locale.ROOT)));
    Optional<CompanyResearchContentV1.TableBlockV1> table =
        companyFinancialTable(instrumentId, market);
    if (table.isPresent()) {
      blocks.add(table.get());
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.CAPTION,
              CompanyResearchContentV1.ToneV1.MUTED,
              session.label(
                  "sxb.ui.company.financials_note",
                  "Model estimates linked to current market cap; not audited statements.")));
    } else {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.MUTED,
              session.label(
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
            session
                .label(CompanyResearchSectionV1.OWNERSHIP.labelKey(), "Ownership & equity")
                .toUpperCase(Locale.ROOT)));
    String notAvailable = session.label("sxb.ui.company.not_available", "N/A");
    OptionalLong shares = session.frozenSharesOutstandingUnits();
    OptionalLong marketCap = session.companyMarketCapMinorUnits(instrumentId, market);
    List<CompanyResearchContentV1.RowV1> rows = new ArrayList<CompanyResearchContentV1.RowV1>();
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "total-shares",
            java.util.Arrays.asList(
                session.label("sxb.ui.company.total_shares", "Total shares"),
                shares.isPresent() ? session.sharesText(shares.getAsLong()) : notAvailable,
                shares.isPresent()
                    ? session.label("sxb.ui.company.frozen_at_start", "Frozen at start")
                    : session.label("sxb.ui.company.not_available", "N/A")),
            shares.isPresent()
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.MUTED));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "market-cap",
            java.util.Arrays.asList(
                session.label("sxb.ui.company.market_cap", "Market cap"),
                marketCap.isPresent() ? session.money(marketCap.getAsLong()) : notAvailable,
                session.label(
                    "sxb.ui.company.market_cap_coverage", "Current price x frozen shares")),
            marketCap.isPresent()
                ? CompanyResearchContentV1.ToneV1.TEXT
                : CompanyResearchContentV1.ToneV1.MUTED));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "free-float-shares",
            java.util.Arrays.asList(
                session.label("sxb.ui.company.free_float_shares", "Free-float shares"),
                session.label("sxb.ui.company.free_float_not_modeled", "Not modeled"),
                session.label("sxb.ui.company.holder_registry_unavailable", "No holder registry")),
            CompanyResearchContentV1.ToneV1.MUTED));
    blocks.add(
        companyTable(
            session.label("sxb.ui.company.equity_evidence", "EQUITY EVIDENCE"),
            java.util.Arrays.asList(
                companyColumn(
                    session.label("sxb.ui.company.financial_metric", "METRIC"),
                    0.40f,
                    130,
                    UiTextAlignment.LEFT),
                companyColumn(
                    session.label("sxb.ui.company.financial_value", "VALUE"),
                    0.24f,
                    80,
                    UiTextAlignment.RIGHT),
                companyColumn(
                    session.label("sxb.ui.company.financial_coverage", "EVIDENCE"),
                    0.36f,
                    140,
                    UiTextAlignment.LEFT)),
            rows));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session.label(
                "sxb.ui.company.ownership_model_note",
                "Total shares use the save-frozen issuance settings; free float and holder "
                    + "registry are not modeled.")));
    if (!state.coveredMarketIds().isEmpty()) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.INFO,
              session.label("sxb.ui.company.covered_markets", "COVERED MARKETS")
                  + " "
                  + state.coveredMarketIds().size()
                  + "   "
                  + session.label("sxb.ui.company.blockers", "BLOCKERS")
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
            session
                .label(CompanyResearchSectionV1.NEWS.labelKey(), "News")
                .toUpperCase(Locale.ROOT)));
    blocks.add(companySignalBalanceBlock(market));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session.label(
                "sxb.ui.company.signal_balance_note",
                "Events use weighted pressure and valuation uses a 5 percent daily fundamental pull; "
                    + "operating result is already in the reference price.")));
    blocks.add(companyFundamentalDriversTable(market.snapshot().instrumentId(), market));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.SECTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session
                .label("sxb.ui.company.news_events_title", "PUBLIC EVENTS")
                .toUpperCase(Locale.ROOT)));
    CompanyNewsFeedV1.FeedV1 feed = companyNewsFeed(market);
    if (feed.rows().isEmpty()) {
      blocks.add(
          companyText(
              CompanyResearchContentV1.TextRoleV1.BODY,
              CompanyResearchContentV1.ToneV1.MUTED,
              session.label("sxb.ui.company.news_empty", "No recent public company news.")));
      return companyResearchContent(blocks, null);
    }
    int pageSize = CompanyResearchViewV1.newsPageCapacity(viewportHeight);
    CompanyNewsFeedV1.PageV1 page = feed.page(session.companyNewsPage, pageSize);
    session.companyNewsPage = page.pageIndex();
    blocks.add(companyNewsTable(page.rows()));
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session.label(
                "sxb.ui.company.news_pressure_note",
                "Public-event pressure is weighted across sources and excludes valuation pull.")));
    int remaining = page.totalRows() - page.pageIndex() * pageSize - page.rows().size();
    blocks.add(
        companyText(
            CompanyResearchContentV1.TextRoleV1.CAPTION,
            CompanyResearchContentV1.ToneV1.MUTED,
            session.label("sxb.ui.company.news_page", "Page")
                + " "
                + (page.pageIndex() + 1)
                + "/"
                + page.pageCount()
                + "   "
                + page.totalRows()
                + " "
                + session.label("sxb.ui.company.news_total", "events")
                + (remaining > 0
                    ? "   " + remaining + " " + session.label("sxb.ui.company.news_more", "more")
                    : "")));
    CompanyResearchContentV1.PagerV1 pager =
        page.pageCount() <= 1
            ? null
            : new CompanyResearchContentV1.PagerV1(
                session.label("sxb.ui.company.news_page", "Page")
                    + " "
                    + (page.pageIndex() + 1)
                    + "/"
                    + page.pageCount(),
                session.label("sxb.ui.company.news_previous", "Previous"),
                session.label("sxb.ui.company.news_next", "Next"),
                page.hasPrevious(),
                page.hasNext(),
                () -> {
                  if (page.hasPrevious()) {
                    session.companyNewsPage = page.pageIndex() - 1;
                    session.workstationRebuildPending = session.nativeWorkstation;
                  }
                },
                () -> {
                  if (page.hasNext()) {
                    session.companyNewsPage = page.pageIndex() + 1;
                    session.workstationRebuildPending = session.nativeWorkstation;
                  }
                });
    return companyResearchContent(blocks, pager);
  }

  private Optional<CompanyResearchContentV1.TableBlockV1> companyFinancialTable(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financialOptional =
        session.companyFinancialForDisplay(instrumentId, market);
    if (!financialOptional.isPresent()) {
      return Optional.empty();
    }
    CompanyFinancialProjectionReadViewV1 financial = financialOptional.get();
    Optional<IndustryDisruptionProjectionV1> disruption =
        Optional.ofNullable(session.companyDisruptionProjectionByInstrument.get(instrumentId));
    Optional<CompanyValuationGapReadViewV1> valuationGap =
        session.companyValuationGapForDisplay(instrumentId, market);
    String notAvailable = session.label("sxb.ui.company.not_available", "N/A");
    long operatingResult = financial.operatingResultMinorUnits().orElse(Long.MIN_VALUE);
    CompanyResearchContentV1.ToneV1 resultTone =
        operatingResult == Long.MIN_VALUE
            ? CompanyResearchContentV1.ToneV1.MUTED
            : operatingResult < 0L
                ? CompanyResearchContentV1.ToneV1.NEGATIVE
                : CompanyResearchContentV1.ToneV1.POSITIVE;
    String scaleSuffix =
        financial.marketCapScaled()
            ? " · " + session.label("sxb.ui.company.market_cap_scale_short", "Market-cap model")
            : "";
    List<CompanyResearchContentV1.RowV1> rows = new ArrayList<CompanyResearchContentV1.RowV1>();
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "market-cap",
            java.util.Arrays.asList(
                session.label("sxb.ui.company.market_cap", "Market cap"),
                financial.marketCapMinorUnits().isPresent()
                    ? session.money(financial.marketCapMinorUnits().getAsLong())
                    : notAvailable,
                session.label(
                    "sxb.ui.company.market_cap_coverage", "Current price x frozen shares")),
            financial.marketCapMinorUnits().isPresent()
                ? CompanyResearchContentV1.ToneV1.INFO
                : CompanyResearchContentV1.ToneV1.MUTED));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "asset-base",
            java.util.Arrays.asList(
                session.label("sxb.ui.company.asset_size_estimate", "Company assets (est.)"),
                financial.assetBaseMinorUnits().isPresent()
                    ? session.money(financial.assetBaseMinorUnits().getAsLong())
                    : notAvailable,
                session.label("sxb.ui.company.asset_model_coverage", "60% of market cap")),
            financial.assetBaseMinorUnits().isPresent()
                ? CompanyResearchContentV1.ToneV1.TEXT
                : CompanyResearchContentV1.ToneV1.MUTED));
    if (valuationGap.isPresent()) {
      CompanyValuationGapReadViewV1 gap = valuationGap.get();
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  session.label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  valuationPercentText(gap.valuationGapPpm()),
                  session.label("sxb.ui.company.fundamental_reference", "Fundamental reference")
                      + " "
                      + TradingTerminalSessionController.priceText(gap.fundamentalReferencePrice())
                      + " · "
                      + session.label("sxb.ui.company.day_convergence", "1-day pull")
                      + " "
                      + valuationPercentText(gap.oneDayConvergenceMovePpm())),
              companyDirectionTone(gap.valuationGapPpm())));
    } else {
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  session.label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  notAvailable,
                  session.label(
                      "sxb.ui.company.signal_balance_valuation_unavailable",
                      "Valuation unavailable")),
              CompanyResearchContentV1.ToneV1.MUTED));
    }
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "income",
            java.util.Arrays.asList(
                session.label("sxb.ui.company.income", "Operating income"),
                financialMetricText(financial.income()),
                financialCoverageText(financial.income()) + scaleSuffix),
            CompanyResearchContentV1.ToneV1.INFO));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "upkeep",
            java.util.Arrays.asList(
                session.label("sxb.ui.company.upkeep", "Operating upkeep"),
                financialMetricText(financial.upkeep()),
                financialCoverageText(financial.upkeep())
                    + (financial.marketCapScaled()
                        ? " · "
                            + session.label(
                                "sxb.ui.company.scaled_with_income", "Scaled with income")
                        : "")),
            CompanyResearchContentV1.ToneV1.TEXT));
    rows.add(
        new CompanyResearchContentV1.RowV1(
            "operating-result",
            java.util.Arrays.asList(
                session.label("sxb.ui.company.operating_result", "Operating result"),
                operatingResult == Long.MIN_VALUE
                    ? notAvailable
                    : session.signedMoney(operatingResult),
                session.label(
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
              + session.label("sxb.ui.company.disruption_facilities", "facilities")
              + scaleSuffix;
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "disruption-remaining",
              java.util.Arrays.asList(
                  session.label("sxb.ui.company.disruption_remaining", "Remaining disruption loss"),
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
                  session.label("sxb.ui.company.disruption_one_day", "1-day disruption exposure"),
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
                  session.label(
                      "sxb.ui.company.disruption_sixty_day", "60-day disruption exposure"),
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
                  session.label(
                      "sxb.ui.company.disruption_one_twenty_day", "120-day disruption exposure"),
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
                  session.label("sxb.ui.company.disruption_permanent_damage", "Permanent damage"),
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
                  session.label("sxb.ui.company.disruption_restart_cost", "Restart cost"),
                  disruptionMetricText(
                      financial.scaledRestartCostMinorUnits(),
                      exposure.allRestartCostKnown(),
                      notAvailable),
                  coverage),
              CompanyResearchContentV1.ToneV1.NEGATIVE));
    }
    return Optional.of(
        companyTable(
            session.label(
                "sxb.ui.company.financials_title", "FINANCIALS / MARKET-CAP MODEL ESTIMATE"),
            java.util.Arrays.asList(
                companyColumn(
                    session.label("sxb.ui.company.financial_metric", "METRIC"),
                    0.34f,
                    110,
                    UiTextAlignment.LEFT),
                companyColumn(
                    session.label("sxb.ui.company.financial_value", "VALUE"),
                    0.28f,
                    90,
                    UiTextAlignment.RIGHT),
                companyColumn(
                    session.label("sxb.ui.company.financial_coverage", "EVIDENCE"),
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
                        : session.label("sxb.ui.company.news_unavailable_direction", "Unavailable"),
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
                : session.label(
                    "sxb.ui.company.market_name_unavailable", "Market details unavailable");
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
                    session.label("sxb.ui.company.news_corporate", "Corporate")),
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
                session.label("sxb.ui.company.news_day", "DATE"), 0.14f, 70, UiTextAlignment.LEFT),
            companyColumn(
                session.label("sxb.ui.company.news_direction", "BIAS"),
                0.12f,
                64,
                UiTextAlignment.LEFT),
            companyColumn(
                session.label("sxb.ui.company.news_type", "EVENT"),
                0.28f,
                120,
                UiTextAlignment.LEFT),
            companyColumn(
                session.label("sxb.ui.company.news_pressure", "EFFECTIVE PRESSURE"),
                0.16f,
                82,
                UiTextAlignment.RIGHT),
            companyColumn(
                session.label("sxb.ui.company.news_market", "MARKET"),
                0.30f,
                150,
                UiTextAlignment.LEFT)),
        rows);
  }

  private CompanyResearchContentV1 companyUnavailableContent(String message) {
    return companyResearchContent(
        java.util.Arrays.<CompanyResearchContentV1.BlockV1>asList(
            companyText(
                CompanyResearchContentV1.TextRoleV1.SECTION,
                CompanyResearchContentV1.ToneV1.MUTED,
                session
                    .label(
                        session.companyResearchSection.labelKey(),
                        companyResearchSectionFallback(session.companyResearchSection))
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
      labels.add(session.label(section.labelKey(), companyResearchSectionFallback(section)));
    }
    return new CompanyResearchContentV1(
        labels, session.companyResearchSection.index(), blocks, pager);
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
        session.companySignalBalanceForDisplay(market);
    long bullishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bullishWeightRaw() : 0L;
    long bearishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bearishWeightRaw() : 0L;
    return CompanyResearchContentV1.signalBalance(bullishWeight, bearishWeight);
  }

  private TradingFormContentV1.SignalBalanceBlockV1 tradingSignalBalanceBlock(
      FillStagedCommitMarketStateV1 market) {
    Optional<CompanyValuationReadViewV1.SignalBalanceV1> balanceOptional =
        session.companySignalBalanceForDisplay(market);
    long bullishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bullishWeightRaw() : 0L;
    long bearishWeight =
        balanceOptional.isPresent() ? balanceOptional.get().bearishWeightRaw() : 0L;
    return TradingFormContentV1.signalBalance(bullishWeight, bearishWeight);
  }

  private CompanyResearchContentV1.TableBlockV1 companyFundamentalDriversTable(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session.companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuation =
        session.companyValuationGapForDisplay(instrumentId, market);
    String notAvailable = session.label("sxb.ui.company.not_available", "N/A");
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
              + session.label("sxb.ui.company.sources", "sources");
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "operating-flash",
              java.util.Arrays.asList(
                  session.label("sxb.ui.company.operating_flash", "Operating flash"),
                  companySignalDirectionText(result),
                  session.signedMoney(result),
                  session.label("sxb.ui.company.income", "Operating income")
                      + " "
                      + financialMetricText(value.income())
                      + " · "
                      + session.label("sxb.ui.company.upkeep", "Operating upkeep")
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
                  session.label("sxb.ui.company.operating_flash", "Operating flash"),
                  session.label("sxb.ui.company.news_unavailable_direction", "Unavailable"),
                  notAvailable,
                  session.label(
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
                  session.label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  companySignalDirectionText(gap.valuationGapPpm()),
                  valuationPercentText(gap.valuationGapPpm()),
                  session.label("sxb.ui.company.fundamental_reference", "Fundamental reference")
                      + " "
                      + TradingTerminalSessionController.priceText(gap.fundamentalReferencePrice())
                      + " · "
                      + session.label("sxb.ui.company.day_convergence", "1-day pull")
                      + " "
                      + valuationPercentText(gap.oneDayConvergenceMovePpm())),
              companyDirectionTone(gap.valuationGapPpm())));
    } else {
      rows.add(
          new CompanyResearchContentV1.RowV1(
              "valuation-gap",
              java.util.Arrays.asList(
                  session.label("sxb.ui.company.valuation_signal", "Valuation gap"),
                  session.label("sxb.ui.company.news_unavailable_direction", "Unavailable"),
                  notAvailable,
                  session.label(
                      "sxb.ui.company.signal_balance_valuation_unavailable",
                      "Valuation unavailable")),
              CompanyResearchContentV1.ToneV1.MUTED));
    }
    return companyTable(
        session.label(
            "sxb.ui.company.current_drivers_title", "CURRENT OPERATING & VALUATION SIGNALS"),
        java.util.Arrays.asList(
            companyColumn(
                session.label("sxb.ui.company.news_type", "EVENT"),
                0.16f,
                72,
                UiTextAlignment.LEFT),
            companyColumn(
                session.label("sxb.ui.company.news_direction", "BIAS"),
                0.12f,
                60,
                UiTextAlignment.LEFT),
            companyColumn(
                session.label("sxb.ui.company.financial_value", "VALUE"),
                0.20f,
                90,
                UiTextAlignment.RIGHT),
            companyColumn(
                session.label("sxb.ui.company.financial_coverage", "EVIDENCE"),
                0.52f,
                200,
                UiTextAlignment.LEFT)),
        rows);
  }

  private String companyFundamentalSummaryLine(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session.companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuation =
        session.companyValuationGapForDisplay(instrumentId, market);
    OptionalLong operatingResult =
        financial.isPresent() ? financial.get().operatingResultMinorUnits() : OptionalLong.empty();
    String operating =
        session.label("sxb.ui.company.operating_flash", "Operating flash")
            + " "
            + (operatingResult.isPresent()
                ? companySignalDirectionText(operatingResult.getAsLong())
                    + " ("
                    + session.signedMoney(operatingResult.getAsLong())
                    + ")"
                : session.label("sxb.ui.company.news_unavailable_direction", "Unavailable"));
    String valuationText =
        session.label("sxb.ui.company.valuation_signal", "Valuation gap")
            + " "
            + (valuation.isPresent()
                ? companySignalDirectionText(valuation.get().valuationGapPpm())
                    + " ("
                    + valuationPercentText(valuation.get().valuationGapPpm())
                    + ", "
                    + session.label("sxb.ui.company.fundamental_reference", "Fundamental reference")
                    + " "
                    + TradingTerminalSessionController.priceText(
                        valuation.get().fundamentalReferencePrice())
                    + ", "
                    + session.label("sxb.ui.company.day_convergence", "1-day pull")
                    + " "
                    + valuationPercentText(valuation.get().oneDayConvergenceMovePpm())
                    + ")"
                : session.label("sxb.ui.company.news_unavailable_direction", "Unavailable"));
    return operating + "   " + valuationText;
  }

  private String companyFundamentalCompactLine(
      String instrumentId, FillStagedCommitMarketStateV1 market) {
    Optional<CompanyFinancialProjectionReadViewV1> financial =
        session.companyFinancialForDisplay(instrumentId, market);
    Optional<CompanyValuationGapReadViewV1> valuation =
        session.companyValuationGapForDisplay(instrumentId, market);
    OptionalLong operatingResult =
        financial.isPresent() ? financial.get().operatingResultMinorUnits() : OptionalLong.empty();
    return session.label("sxb.ui.company.operating_flash", "Operating flash")
        + " "
        + (operatingResult.isPresent()
            ? companySignalDirectionText(operatingResult.getAsLong())
                + " "
                + session.signedMoney(operatingResult.getAsLong())
            : session.label("sxb.ui.company.news_unavailable_direction", "Unavailable"))
        + "   "
        + session.label("sxb.ui.company.valuation_signal", "Valuation gap")
        + " "
        + (valuation.isPresent()
            ? companySignalDirectionText(valuation.get().valuationGapPpm())
                + " "
                + valuationPercentText(valuation.get().valuationGapPpm())
            : session.label("sxb.ui.company.news_unavailable_direction", "Unavailable"));
  }

  private String companySignalDirectionText(long signedModelValue) {
    if (signedModelValue > 0L) {
      return session.label("sxb.ui.company.news_bullish", "Bullish");
    }
    if (signedModelValue < 0L) {
      return session.label("sxb.ui.company.news_bearish", "Bearish");
    }
    return session.label("sxb.ui.company.news_neutral", "Neutral");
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
        session.companyFinancialForDisplay(instrumentId, market);
    String notAvailable = session.label("sxb.ui.company.not_available", "N/A");
    String marketCap =
        financial.isPresent() && financial.get().marketCapMinorUnits().isPresent()
            ? session.money(financial.get().marketCapMinorUnits().getAsLong())
            : session.companyMarketCapText(instrumentId, market);
    String assetEstimate =
        financial.isPresent() && financial.get().assetBaseMinorUnits().isPresent()
            ? session.money(financial.get().assetBaseMinorUnits().getAsLong())
            : notAvailable;
    String monthlyIncome =
        financial.isPresent() ? financialMetricText(financial.get().income()) : notAvailable;
    return session.label("sxb.ui.company.market_cap", "Market cap")
        + " "
        + marketCap
        + "   "
        + session.label("sxb.ui.company.asset_proxy", "Company assets (est.)")
        + " "
        + assetEstimate
        + "   "
        + session.label("sxb.ui.company.economic_flow", "Monthly operating income (est.)")
        + " "
        + monthlyIncome
        + "   "
        + session.label("sxb.ui.company.covered_markets", "Covered markets")
        + " "
        + state.coveredMarketIds().size();
  }

  private String companyObservationText(CompanyLifecycleStateV1 state) {
    return session.label("sxb.ui.company.last_observation", "LAST OBSERVATION")
        + " "
        + (state.lastValidObservationGameDay() < 0L
            ? session.label("sxb.ui.company.not_available", "N/A")
            : session.label("sxb.ui.company.game_day", "Game date")
                + " "
                + StarsectorCampaignTime.gameDate(state.lastValidObservationGameDay()))
        + "   "
        + session.label("sxb.ui.company.blockers", "BLOCKERS")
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
            (session.terminalOrderHistory
                    ? session.label("sxb.ui.orders.history_title", "ORDER HISTORY")
                    : session.label("sxb.ui.orders.section", "WORKING ORDERS"))
                .toUpperCase(Locale.ROOT)));
    toolbar.add(
        readOnlyAction(
            "order-view",
            session.label("sxb.ui.orders.view", "VIEW")
                + ": "
                + (session.terminalOrderHistory
                    ? session.label("sxb.ui.orders.history", "HISTORY")
                    : session.label("sxb.ui.orders.active", "ACTIVE"))
                + "  >",
            true,
            session.terminalOrderHistory,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_ORDER_HISTORY_TOGGLE)));
    if (!session.terminalOrderHistory) {
      toolbar.add(
          readOnlyAction(
              "order-filter",
              session.label("sxb.ui.orders.filter", "FILTER")
                  + ": "
                  + session.orderFilterText()
                  + "  >",
              true,
              session.orderFilter != OrderFilter.ALL,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_ORDER_FILTER_CYCLE)));
    }
    List<OrderReadViewV1> filtered = session.filteredOrders(snapshot);
    session.ensureSelectedOrder(snapshot, filtered);
    List<OrderReadViewV1> visible = filtered;
    if (visible.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session.terminalOrderHistory
                  ? session.label(
                      "sxb.ui.orders.history_empty", "No terminal orders are available.")
                  : session.label(
                      "sxb.ui.orders.filter_empty",
                      "No working orders match this status filter.")));
    } else {
      List<ReadOnlyDataContentV1.ColumnV1> columns =
          java.util.Arrays.asList(
              readOnlyColumn(
                  session.label("sxb.ui.ticket.side", "SIDE"), 0.08f, 52, UiTextAlignment.LEFT),
              readOnlyColumn(
                  session.label("sxb.ui.orders.limit", "TYPE"), 0.12f, 66, UiTextAlignment.LEFT),
              readOnlyColumn(
                  session.label("sxb.ui.account.company", "COMPANY"),
                  0.34f,
                  180,
                  UiTextAlignment.LEFT),
              readOnlyColumn(
                  session.label("sxb.ui.orders.quantity", "QTY"), 0.13f, 80, UiTextAlignment.RIGHT),
              readOnlyColumn(
                  session.label("sxb.ui.orders.trigger", "PRICE"),
                  0.13f,
                  80,
                  UiTextAlignment.RIGHT),
              readOnlyColumn(
                  session.label("sxb.ui.company.lifecycle_status", "STATUS"),
                  0.20f,
                  110,
                  UiTextAlignment.LEFT));
      List<ReadOnlyDataContentV1.RowV1> rows =
          new ArrayList<ReadOnlyDataContentV1.RowV1>(visible.size());
      for (OrderReadViewV1 view : visible) {
        OrderV2 order = view.order();
        String priceText =
            order.limitPrice().isPresent()
                ? TradingTerminalSessionController.priceText(order.limitPrice().get())
                : order.triggerPrice().isPresent()
                    ? TradingTerminalSessionController.priceText(order.triggerPrice().get())
                    : session.label("sxb.ui.orders.market", "MKT");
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
                    session.sideText(order.side()),
                    session.orderTypeText(order.orderType()) + session.orderExecutionSuffix(order),
                    session.instrumentDisplayName(order.instrumentId()),
                    order.remainingQuantity().units() + "/" + order.requestedQuantity().units(),
                    priceText,
                    session.orderStatusText(order.status())),
                tone));
      }
      blocks.add(
          readOnlyTable(
              "",
              columns,
              rows,
              session.selectedOrderId,
              (row, index) ->
                  buttonPressed(
                      TradingTerminalSessionController.OPTION_SELECT_ORDER_PREFIX + row.rowId())));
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
            session.label("sxb.ui.account.positions", "POSITIONS").toUpperCase(Locale.ROOT)));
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
              session.label("sxb.ui.account.no_positions", "No open positions.")));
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
      if (modes[index] == session.accountActivityMode) {
        selectedIndex = index;
      }
    }
    int capacity = accountActivityCapacity(viewportHeight);
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    int itemCount;
    if (session.accountActivityMode == AccountActivityMode.LEDGER) {
      itemCount = snapshot.account().recentLedgerEvents().size();
      if (itemCount == 0) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.BODY,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                session.label(
                    "sxb.ui.account.activity.no_ledger", "No committed account movements.")));
      } else {
        for (AccountLedgerEventV1 event :
            TradingListWindowV1.page(
                snapshot.account().recentLedgerEvents(), session.accountActivityPage, capacity)) {
          blocks.add(
              readOnlyText(
                  ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                  ReadOnlyDataContentV1.ToneV1.TEXT,
                  ledgerEventText(event)));
        }
      }
    } else if (session.accountActivityMode == AccountActivityMode.RISK) {
      RiskEventTimelineViewV1 timeline = session.riskTimeline(snapshot);
      itemCount = timeline.events().size();
      if (itemCount == 0) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.BODY,
                ReadOnlyDataContentV1.ToneV1.MUTED,
                session.label("sxb.ui.account.activity.no_risk", "No committed risk events.")));
      } else {
        for (RiskEventTimelineViewV1.EventV1 event :
            TradingListWindowV1.page(timeline.events(), session.accountActivityPage, capacity)) {
          String detail =
              event.kind() == RiskEventTimelineViewV1.EventKindV1.MARKET
                      && !event.detail().isEmpty()
                  ? "  " + session.instrumentDisplayName(event.detail())
                  : "";
          blocks.add(
              readOnlyText(
                  ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                  readOnlyRiskEventTone(event.severity()),
                  session.riskEventKindText(event.kind())
                      + "  "
                      + session.riskEventSeverityText(event.severity())
                      + "  "
                      + session.label("sxb.ui.orders.fill_tick", "TICK")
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
                session.label("sxb.ui.orders.no_fills", "No fills in this session.")));
      } else {
        blocks.add(
            readOnlyTable(
                "",
                fillColumns(),
                fillRows(TradingListWindowV1.page(fills, session.accountActivityPage, capacity)),
                "",
                null));
      }
    }
    int pages = Math.max(1, TradingListWindowV1.pageCount(itemCount, Math.max(1, capacity)));
    session.accountActivityPage = Math.max(0, Math.min(session.accountActivityPage, pages - 1));
    ReadOnlyDataContentV1.PagerV1 pager =
        new ReadOnlyDataContentV1.PagerV1(
            session.label("sxb.ui.account.activity.page", "PAGE")
                + " "
                + (session.accountActivityPage + 1)
                + "/"
                + pages,
            "<",
            ">",
            session.accountActivityPage > 0,
            session.accountActivityPage + 1 < pages,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_ACTIVITY_PREVIOUS),
            () -> buttonPressed(TradingTerminalSessionController.OPTION_ACCOUNT_ACTIVITY_NEXT));
    return new ReadOnlyDataContentV1(
        labels,
        selectedIndex,
        index ->
            buttonPressed(
                TradingTerminalSessionController.OPTION_ACCOUNT_ACTIVITY_PREFIX
                    + modes[index].id()),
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
            session.label("sxb.ui.runtime.stale_short", "LIVE DATA STALE / TRADING DISABLED")));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session.label(
                "sxb.ui.runtime.stale",
                "Live data is temporarily unreadable. Trading is disabled; showing the last committed view.")));
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(current);
    if (selected.isPresent()) {
      FillStagedCommitMarketStateV1 market = selected.get();
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.TEXT,
              session.instrumentDisplayName(market.snapshot().instrumentId())));
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.CAPTION,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session.label("sxb.ui.runtime.reference_price", "Reference price")
                  + " "
                  + TradingTerminalSessionController.priceText(market.snapshot().cleanMark())
                  + "  "
                  + session.label("sxb.ui.runtime.bid", "Bid")
                  + " "
                  + TradingTerminalSessionController.priceText(market.snapshot().bid())
                  + "  "
                  + session.label("sxb.ui.runtime.ask", "Ask")
                  + " "
                  + TradingTerminalSessionController.priceText(market.snapshot().ask())));
    } else {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session.label("sxb.ui.order.no_market", "No committed market is available.")));
    }
    CashTradingAccountReadViewV1 account = current.account();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            session.label("sxb.ui.runtime.account", "Account")
                + "  "
                + session.label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session.money(account.cashFree().minorUnits())
                + "  "
                + session.label("sxb.ui.runtime.reserved", "Reserved")
                + " "
                + session.money(account.orderReserved().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session.label("sxb.ui.runtime.position_value", "Position value")
                + " "
                + session.money(current.positionValueMinorUnits())
                + "  "
                + session.label("sxb.ui.runtime.positions", "Positions")
                + " "
                + current.positionLots().size()
                + "  "
                + session.label("sxb.ui.runtime.active_orders", "Active orders")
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
    PositionAggregate position =
        TradingTerminalSessionController.aggregatePositions(current.positionLots())
            .get(instrumentId);
    if (position != null
        && !position.overflow
        && position.units > 0L
        && position.costMinor != Long.MIN_VALUE) {
      String average =
          TradingTerminalSessionController.HOLDING_PRICE_DISPLAY_PROJECTION.averageCostPriceText(
              position.costMinor, position.units);
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.INFO,
              session.label("sxb.ui.company.position_units", "Position")
                  + "  "
                  + position.units
                  + "  "
                  + session.label("sxb.ui.workstation.average_cost", "Average cost")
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
              session.label("sxb.ui.runtime.active_orders", "Active orders")));
      for (OrderReadViewV1 view : TradingTerminalSessionController.limited(active, 3)) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                ReadOnlyDataContentV1.ToneV1.TEXT,
                session.orderStatusText(view.order().status())
                    + "  "
                    + session.orderTypeText(view.order().orderType())
                    + " "
                    + session.sideText(view.order().side())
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
              session.label("sxb.ui.orders.fills", "Fills")));
      for (CashTradingAccountReadViewV1.FillV1 fill :
          TradingTerminalSessionController.limited(TradingListWindowV1.latestFirst(fills, 3), 3)) {
        blocks.add(
            readOnlyText(
                ReadOnlyDataContentV1.TextRoleV1.CAPTION,
                ReadOnlyDataContentV1.ToneV1.TEXT,
                session.sideText(fill.side())
                    + " "
                    + fill.quantity().units()
                    + " @ "
                    + TradingTerminalSessionController.priceText(fill.fillPrice())));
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
            session.label("sxb.ui.account.company", "COMPANY"), 0.22f, 120, UiTextAlignment.LEFT),
        readOnlyColumn(
            session.label("sxb.ui.orders.quantity", "QTY"), 0.10f, 54, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session.label("sxb.ui.position.entry", "AVG"), 0.12f, 70, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session.label("sxb.ui.workstation.last", "LAST"), 0.12f, 70, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session.label("sxb.ui.runtime.position_value", "VALUE"),
            0.18f,
            100,
            UiTextAlignment.RIGHT),
        readOnlyColumn(
            session.label("sxb.ui.position.pnl", "PNL"), 0.26f, 130, UiTextAlignment.RIGHT));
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
            ? session.signedMoney(summary.totalUnrealizedPnlMinorUnits().getAsLong())
            : "-";
    return session.label("sxb.ui.account.unrealized_pl", "Unrealized P&L")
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
              ? TradingTerminalSessionController.HOLDING_PRICE_DISPLAY_PROJECTION
                  .averageCostPriceText(
                      position.signedCostMinorUnits().getAsLong(),
                      position.signedUnits().getAsLong())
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
                  session.instrumentDisplayName(position.instrumentId()),
                  position.signedUnits().isPresent()
                      ? Long.toString(position.signedUnits().getAsLong())
                      : "-",
                  average,
                  position.lastMarkRaw().isPresent()
                      ? TradingTerminalSessionController.priceText(
                          Price.ofRaw(position.lastMarkRaw().getAsLong()))
                      : "-",
                  valued && position.marketValueMinorUnits().isPresent()
                      ? session.money(position.marketValueMinorUnits().getAsLong())
                      : "-",
                  valued ? session.signedMoney(pnl) : "-"),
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
            session.label("sxb.ui.risk.dashboard", "RISK & MARGIN").toUpperCase(Locale.ROOT)));
    Optional<RiskAccountProjectionReadViewV1> projectionOptional =
        session.riskAccountProjection(snapshot);
    if (!projectionOptional.isPresent()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.WARNING,
              session.label("sxb.ui.risk.unavailable", "Risk projection unavailable")));
      return;
    }
    RiskAccountProjectionReadViewV1 projection = projectionOptional.get();
    if (!projection.riskSnapshot().isPresent()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.WARNING,
              session.label("sxb.ui.risk.unavailable", "Risk snapshot unavailable")
                  + ": "
                  + session.riskUnavailableReasonText(projection.unavailableReason())));
      return;
    }
    StockRiskSnapshotV1 risk = projection.riskSnapshot().get();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            readOnlyRiskTone(risk.status()),
            session.riskStatusText(risk.status())
                + "   "
                + session.label("sxb.ui.runtime.margin_ratio", "MARGIN")
                + " "
                + session.marginRatioText(risk)
                + "   "
                + session.label("sxb.ui.risk.margin_equity", "EQUITY")
                + " "
                + session.money(risk.marginEquity().minorUnits())
                + "   "
                + session.label("sxb.ui.runtime.available_margin", "AVAILABLE")
                + " "
                + session.money(risk.availableMargin().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.INFO,
            session.label("sxb.ui.risk.gross_exposure", "GROSS")
                + " "
                + session.money(risk.grossExposure().minorUnits())
                + "   "
                + session.label("sxb.ui.risk.net_exposure", "NET")
                + " "
                + session.money(risk.netExposure().minorUnits())
                + "   "
                + session.label("sxb.ui.risk.initial_margin", "INITIAL")
                + " "
                + session.money(risk.initialMargin().minorUnits())
                + "   "
                + session.label("sxb.ui.risk.maintenance_margin", "MAINTENANCE")
                + " "
                + session.money(risk.maintenanceMargin().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            risk.loan().isPositive() || risk.debt().isPositive() || risk.payable().isPositive()
                ? ReadOnlyDataContentV1.ToneV1.WARNING
                : ReadOnlyDataContentV1.ToneV1.MUTED,
            session.label("sxb.ui.risk.loan", "LOAN")
                + " "
                + session.money(risk.loan().minorUnits())
                + "   "
                + session.label("sxb.ui.risk.debt", "DEBT")
                + " "
                + session.money(risk.debt().minorUnits())
                + "   "
                + session.label("sxb.ui.risk.payable", "PAYABLE")
                + " "
                + session.money(risk.payable().minorUnits())
                + "   "
                + session.label("sxb.ui.risk.risk_buffer", "RISK BUFFER")
                + " "
                + session.money(risk.riskBuffer().minorUnits())));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            projection.buyInRequiredContractCount() > 0L
                ? ReadOnlyDataContentV1.ToneV1.WARNING
                : ReadOnlyDataContentV1.ToneV1.MUTED,
            session.label("sxb.ui.risk.recalled", "RECALLED")
                + " "
                + projection.recalledContractCount()
                + "   "
                + session.label("sxb.ui.risk.buy_in", "BUY-IN")
                + " "
                + projection.buyInRequiredContractCount()
                + "   "
                + session.label("sxb.ui.risk.active_orders", "RISK ORDERS")
                + " "
                + projection.activeRiskOrderCount()
                + "   "
                + session.label("sxb.ui.risk.breaker.title", "CIRCUIT BREAKERS")
                + " "
                + snapshot.circuitBreakerEvidence().size()));
  }

  private List<ReadOnlyDataContentV1.ColumnV1> fillColumns() {
    return java.util.Arrays.asList(
        readOnlyColumn(
            session.label("sxb.ui.ticket.side", "SIDE"), 0.10f, 52, UiTextAlignment.LEFT),
        readOnlyColumn(
            session.label("sxb.ui.account.company", "COMPANY"), 0.32f, 130, UiTextAlignment.LEFT),
        readOnlyColumn(
            session.label("sxb.ui.orders.quantity", "QTY"), 0.12f, 56, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session.label("sxb.ui.orders.trigger", "PRICE"), 0.14f, 64, UiTextAlignment.RIGHT),
        readOnlyColumn(session.label("sxb.ui.orders.fee", "FEE"), 0.14f, 64, UiTextAlignment.RIGHT),
        readOnlyColumn(
            session.label("sxb.ui.position.pnl", "P&L"), 0.18f, 80, UiTextAlignment.RIGHT));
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
                  session.sideText(fill.side()),
                  session.instrumentDisplayName(fill.instrumentId()),
                  Long.toString(fill.quantity().units()),
                  TradingTerminalSessionController.priceText(fill.fillPrice()),
                  session.optionalMoney(fill.feeMinorUnits()),
                  session.optionalSignedMoney(fill.realizedPnlMinorUnits())),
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
        companyResearchContent(session.displaySnapshot().orElse(null), viewHeight);
    companyResearchView =
        new CompanyResearchViewV1(
            viewWidth, viewHeight, content, this::selectCompanyResearchSection);
    if (companySectionSlideFrom != null) {
      int previous = companySectionSlideFrom.index();
      int current = session.companyResearchSection.index();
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
    if (next != session.companyResearchSection) {
      companySectionSlideFrom = session.companyResearchSection;
      companySectionSlideStartNanos = System.nanoTime();
    }
    session.companyResearchSection = next;
    session.companyNewsPage = 0;
    session.workstationRebuildPending = session.nativeWorkstation;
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
      return session.label("sxb.ui.company.not_available", "N/A");
    }
    String known = session.money(metric.knownSumMinorUnits());
    return metric.complete()
        ? known
        : known + " (" + session.label("sxb.ui.company.partial", "Partial") + ")";
  }

  private String financialCoverageText(CompanyFinancialProjectionReadViewV1.MetricV1 metric) {
    return metric.presentSourceCount()
        + "/"
        + metric.sourceCount()
        + " "
        + session.label("sxb.ui.company.sources", "sources");
  }

  private String disruptionMetricText(OptionalLong value, boolean allKnown, String notAvailable) {
    if (!value.isPresent()) {
      return notAvailable;
    }
    String known = session.money(value.getAsLong());
    return allKnown
        ? known
        : known + " (" + session.label("sxb.ui.company.partial", "Partial") + ")";
  }

  private CompanyNewsFeedV1.FeedV1 companyNewsFeed(FillStagedCommitMarketStateV1 market) {
    String instrumentId = market.snapshot().instrumentId();
    List<PublicMarketSignalV1> signals =
        market.participantContext().isPresent()
            ? market.participantContext().get().sourceSignals()
            : Collections.<PublicMarketSignalV1>emptyList();
    List<GameMarketObservation> markets = companyMarketObservations(instrumentId);
    long gameDay = market.snapshot().dayId();
    CompanyLifecycleStateV1 company = session.companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return CompanyNewsFeedV1.project(markets, signals, gameDay);
    }
    return CompanyNewsFeedV1.projectWithHistory(
        markets, signals, gameDay, companyNewsArchiveForDisplay(), company.identity().companyId());
  }

  private CompanyNewsArchiveSnapshotV1 companyNewsArchiveForDisplay() {
    CommittedSnapshotV1 current = session.displaySnapshot().orElse(null);
    TradingRuntimeSessionV1 runtime = session.displayRuntimeSession().orElse(null);
    if (current == null) {
      session.companyNewsArchiveSnapshot = null;
      session.companyNewsArchiveRuntime = null;
      session.companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
      return session.companyNewsArchive;
    }
    if (current == session.companyNewsArchiveSnapshot
        && runtime == session.companyNewsArchiveRuntime) {
      return session.companyNewsArchive;
    }
    if (runtime == null) {
      return current == session.companyNewsArchiveSnapshot
          ? session.companyNewsArchive
          : new CompanyNewsArchiveSnapshotV1();
    }
    try {
      CompanyNewsArchiveSnapshotV1 archived =
          runtime.companyNewsArchive().orElse(new CompanyNewsArchiveSnapshotV1());
      session.companyNewsArchiveSnapshot = current;
      session.companyNewsArchiveRuntime = runtime;
      session.companyNewsArchive = archived;
      return archived;
    } catch (RuntimeException | LinkageError failure) {
      session.logUiWarning("company news archive unavailable", failure);
      session.companyNewsArchiveSnapshot = current;
      session.companyNewsArchiveRuntime = runtime;
      session.companyNewsArchive = new CompanyNewsArchiveSnapshotV1();
      return session.companyNewsArchive;
    }
  }

  private List<GameMarketObservation> companyMarketObservations(String instrumentId) {
    if (!session.snapshot.isPresent() || instrumentId == null) {
      return Collections.emptyList();
    }
    CompanyLifecycleStateV1 company = session.companyForInstrumentPresentation(instrumentId);
    if (company == null || company.coveredMarketIds().isEmpty()) {
      return Collections.emptyList();
    }
    Set<String> covered = new TreeSet<String>(company.coveredMarketIds());
    List<GameMarketObservation> result = new ArrayList<GameMarketObservation>();
    for (GameMarketObservation market : session.snapshot.get().markets()) {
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
      return session.label(
          "sxb.ui.company.market_footprint_empty", "No public market footprint is available.");
    }
    String joined = String.join(", ", names);
    int remaining = state.coveredMarketIds().size() - names.size();
    return remaining > 0 ? joined + " +" + remaining : joined;
  }

  private String economyMarketName(String marketId) {
    if (session.snapshot.isPresent()) {
      for (org.sectorbourse.adapters.starsector.observation.GameMarketObservation market :
          session.snapshot.get().markets()) {
        if (market.marketId().equals(marketId)) {
          return market.name();
        }
      }
    }
    return session.label("sxb.ui.company.market_name_unavailable", "Market details unavailable");
  }

  private String companyBlockerSummary(CompanyLifecycleStateV1 state) {
    if (state.blockers().isEmpty()) {
      return session.label("sxb.ui.company.blockers_none", "None");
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
        return session.label("sxb.ui.company.blocker.player_owned", "Player-controlled market");
      case NON_PUBLIC_MARKET:
        return session.label("sxb.ui.company.blocker.non_public", "Non-public market");
      case UNCLASSIFIED_INDUSTRY:
        return session.label("sxb.ui.company.blocker.unclassified", "Industry not classified");
      case INSUFFICIENT_COMPLETE_WINDOW:
        return session.label("sxb.ui.company.blocker.window", "Observation period incomplete");
      case INSUFFICIENT_ECONOMIC_FLOW:
        return session.label("sxb.ui.company.blocker.flow", "Operating value too low");
      case INSUFFICIENT_ASSET_PROXY:
        return session.label("sxb.ui.company.blocker.assets", "Asset value too low");
      case INSUFFICIENT_SECTOR_COVERAGE:
        return session.label("sxb.ui.company.blocker.coverage", "Industry coverage incomplete");
      case QUALITY_NOT_VALID:
        return session.label("sxb.ui.company.blocker.quality", "Market data quality insufficient");
      case HISTORY_NOT_MATURE:
        return session.label("sxb.ui.company.blocker.history", "Company history incomplete");
      case OWNERSHIP_REVIEW:
        return session.label("sxb.ui.company.blocker.ownership", "Ownership review pending");
      case MARKET_MISSING:
        return session.label("sxb.ui.company.blocker.market_missing", "Market data missing");
      case INSTRUMENT_SUSPENDED:
        return session.label("sxb.ui.company.blocker.suspended", "Trading suspended");
      case DELIST_PENDING:
        return session.label("sxb.ui.company.blocker.delisting", "Delisting pending");
      case SETTLED:
        return session.label("sxb.ui.company.blocker.settled", "Settled");
      default:
        throw new AssertionError("unreachable company blocker");
    }
  }

  private String companySignalKindText(PublicMarketSignalKindV1 kind) {
    switch (kind) {
      case MARKET_STRESS:
        return session.label("sxb.ui.attribution.kind.market_stress", "Market stress");
      case MARKET_RECOVERY:
        return session.label("sxb.ui.attribution.kind.market_recovery", "Market recovery");
      case INDUSTRY_DISRUPTION:
        return session.label("sxb.ui.attribution.kind.industry_disruption", "Industry disruption");
      case INDUSTRY_ONLINE:
        return session.label("sxb.ui.attribution.kind.industry_online", "Industry online");
      case INDUSTRY_UPGRADED:
        return session.label("sxb.ui.attribution.kind.industry_upgraded", "Industry upgraded");
      case INDUSTRY_OFFLINE:
        return session.label("sxb.ui.attribution.kind.industry_offline", "Industry offline");
      case COMMODITY_DEFICIT:
        return session.label("sxb.ui.attribution.kind.commodity_deficit", "Commodity deficit");
      case COMMODITY_EXCESS:
        return session.label("sxb.ui.attribution.kind.commodity_excess", "Commodity excess");
      case CAMPAIGN_EVENT:
        return session.label("sxb.ui.attribution.kind.campaign_event", "Campaign event");
      case FACTION_HOSTILITY:
        return session.label("sxb.ui.attribution.kind.faction_hostility", "Faction hostility");
      case COLONY_ESTABLISHED:
        return session.label("sxb.ui.attribution.kind.colony_established", "Colony established");
      case COLONY_LOST:
        return session.label("sxb.ui.attribution.kind.colony_lost", "Colony lost");
      case MARKET_UPGRADED:
        return session.label("sxb.ui.attribution.kind.market_upgraded", "Market upgraded");
      case MARKET_DOWNGRADED:
        return session.label("sxb.ui.attribution.kind.market_downgraded", "Market downgraded");
      case STATION_ADDED:
        return session.label("sxb.ui.attribution.kind.station_added", "Station added");
      case STATION_REMOVED:
        return session.label("sxb.ui.attribution.kind.station_removed", "Station removed");
      case GATEWAY_OPENED:
        return session.label("sxb.ui.attribution.kind.gateway_opened", "Gateway opened");
      case TERRAFORMING_COMPLETED:
        return session.label(
            "sxb.ui.attribution.kind.terraforming_completed", "Terraforming completed");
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
        return session.label("sxb.ui.company.news_lifecycle_registered", "Company registered");
      case COMPANY_LISTED:
        return session.label("sxb.ui.company.lifecycle.active_short", "Listed");
      case INSTRUMENT_SUSPENDED:
        return session.label("sxb.ui.company.lifecycle.suspended", "Suspended");
      case DELIST_REVIEW_STARTED:
        return session.label("sxb.ui.company.lifecycle.delisting", "Delisting");
      case INSTRUMENT_SETTLED:
        return session.label("sxb.ui.company.lifecycle.settled", "Settled");
      case MARKET_TOMBSTONE_CONFIRMED:
        return session.label("sxb.ui.company.news_lifecycle_market_removed", "Market removed");
      case MARKET_REPLACED:
        return session.label("sxb.ui.company.news_lifecycle_market_replaced", "Market replaced");
      case ENVIRONMENT_RESET:
        return session.label("sxb.ui.company.news_lifecycle_economy_reset", "Economy reset");
      default:
        return session.label("sxb.ui.company.news_lifecycle_update", "Corporate update");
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
            session.label("sxb.ui.orders.control", "ORDER CONTROL").toUpperCase(Locale.ROOT)));
    if (session.terminalOrderHistory) {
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
              session.label("sxb.ui.orders.history_title", "ORDER HISTORY")
                  + " "
                  + snapshot.terminalOrders().size()
                  + "   "
                  + session.orderStatusText(OrderStatus.COMPLETED)
                  + " "
                  + completed
                  + "   "
                  + session.orderStatusText(OrderStatus.CANCELLED)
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
              session.label("sxb.ui.orders.section", "Working orders")
                  + " "
                  + snapshot.activeOrders().size()
                  + "   "
                  + session.label("sxb.ui.ticket.buy", "BUY")
                  + " "
                  + buys
                  + "   "
                  + session.label("sxb.ui.ticket.sell", "SELL")
                  + " "
                  + sells));
    }
    String marginRatio =
        snapshot.riskResult().flatMap(result -> result.snapshot()).isPresent()
            ? session.marginRatioText(snapshot.riskResult().get().snapshot().get())
            : "-";
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            session.label("sxb.ui.runtime.reserved", "RESERVED")
                + " "
                + session.money(snapshot.account().orderReserved().minorUnits())
                + "   "
                + session.label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session.money(snapshot.account().cashFree().minorUnits())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            riskTone(snapshot),
            session.label("sxb.ui.runtime.risk", "RISK")
                + " "
                + session.riskStateText(snapshot)
                + "   "
                + session.label("sxb.ui.runtime.margin_ratio", "Margin ratio")
                + " "
                + marginRatio));
    Optional<OrderReadViewV1> selected = session.selectedOrder(snapshot);
    if (!selected.isPresent()) {
      blocks.add(TradingFormContentV1.divider());
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              session.terminalOrderHistory
                  ? session.label(
                      "sxb.ui.orders.select_history_prompt",
                      "Select a historical order to inspect its details.")
                  : session.label(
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
            session.label("sxb.ui.orders.selected", "SELECTED ORDER").toUpperCase(Locale.ROOT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.TITLE,
            TradingFormContentV1.ToneV1.ACCENT,
            session.instrumentDisplayName(order.instrumentId())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            order.side() == OrderSide.SELL
                ? TradingFormContentV1.ToneV1.NEGATIVE
                : TradingFormContentV1.ToneV1.POSITIVE,
            session.sideText(order.side())
                + "  "
                + session.orderTypeText(order.orderType())
                + "  "
                + session.orderStatusText(order.status())));
    order
        .reasonCode()
        .ifPresent(
            reason ->
                blocks.add(
                    TradingFormContentV1.text(
                        TradingFormContentV1.TextRoleV1.CAPTION,
                        TradingFormContentV1.ToneV1.MUTED,
                        session.label("sxb.ui.orders.reason", "REASON")
                            + " "
                            + session.orderReasonText(reason))));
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
            session.label("sxb.ui.orders.quantity", "QUANTITY")
                + " "
                + order.remainingQuantity().units()
                + "/"
                + order.requestedQuantity().units()
                + "   "
                + session.label("sxb.ui.orders.filled", "FILLED")
                + " "
                + (filled < 0L ? "-" : Long.toString(filled))));
    String price =
        order.limitPrice().isPresent()
            ? TradingTerminalSessionController.priceText(order.limitPrice().get())
            : order.triggerPrice().isPresent()
                ? TradingTerminalSessionController.priceText(order.triggerPrice().get())
                : session.label("sxb.ui.orders.market", "MKT");
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.INFO,
            session.label("sxb.ui.orders.trigger", "PRICE")
                + " "
                + price
                + "   "
                + session.label("sxb.ui.orders.time_in_force", "TIF")
                + " "
                + session.orderTimeInForceText(order.timeInForce())));
    if (selected.get().reservation().isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              session.label("sxb.ui.runtime.reserved", "RESERVED")
                  + " "
                  + session.money(
                      selected.get().reservation().get().totalCashReservation().minorUnits())));
    } else if (session.terminalOrderHistory) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              session.label(
                  "sxb.ui.orders.history_read_only",
                  "Terminal orders cannot be cancelled and reserve no cash")));
    }
    if (!order.status().isTerminal()) {
      String actionId = TradingTerminalSessionController.OPTION_CANCEL_PREFIX + order.orderId();
      blocks.add(TradingFormContentV1.spacer(2));
      blocks.add(
          TradingFormContentV1.row(
              28,
              4,
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "cancel-selected-order",
                      session.label("sxb.ui.orders.cancel_action", "CANCEL ORDER"),
                      !session.isRuntimeViewStale(),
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
            session
                .productLabel("sxb.ui.company.actions", "CORPORATE ACTIONS", "公司行动")
                .toUpperCase(Locale.ROOT)));
    Optional<CompanyCatalogEntryV1> catalogCompany = session.selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.INFO,
              session.productLabel("sxb.ui.company.lifecycle_status", "LIFECYCLE", "生命周期")
                  + " "
                  + session.catalogCompanyStatusText(catalogCompany.get())));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              session.productLabel(
                  "sxb.ui.company.catalog_trade_unavailable",
                  "Trading is unavailable because this catalog candidate has no listed instrument "
                      + "in the current save.",
                  "该公司是目录候选，当前存档没有对应上市标的，因此不能交易。")));
      return new TradingFormContentV1(blocks);
    }
    appendSelectedCompanySideSummary(blocks, snapshot);
    if (!session.dividendUiProvider.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              session.productLabel(
                  "sxb.ui.dividend.empty.no_runtime",
                  "No dividend runtime is active in this stock-only session.",
                  "当前股票模式没有运行中的分红系统。")));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.INFO,
              session.label("sxb.ui.company.lifecycle_status", "LIFECYCLE")
                  + " "
                  + companyLifecycleForSelected(snapshot)));
      return new TradingFormContentV1(blocks);
    }
    appendDividendSideBlocks(blocks);
    return new TradingFormContentV1(blocks);
  }

  private void appendSelectedCompanySideSummary(
      List<TradingFormContentV1.BlockV1> blocks, CommittedSnapshotV1 snapshot) {
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return;
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    CompanyLifecycleStateV1 company = session.companyForInstrumentPresentation(instrumentId);
    if (company == null) {
      return;
    }
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.INFO,
            session.label("sxb.ui.company.faction", "FACTION")
                + " "
                + session.factionDisplayName(company.identity().factionId())
                + "   "
                + session.label("sxb.ui.company.industry", "INDUSTRY")
                + " "
                + session.sectorDisplayName(company.identity().normalizedSector())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            company.listed() ? TradingFormContentV1.ToneV1.TEXT : TradingFormContentV1.ToneV1.MUTED,
            session.label("sxb.ui.company.lifecycle_status", "STATUS")
                + " "
                + session.companyLifecycleText(company.instrumentLifecycle())
                + "   "
                + session.label("sxb.ui.company.listed", "LISTING")
                + " "
                + (company.listed()
                    ? session.label("sxb.ui.company.listed_active", "ACTIVE")
                    : session.label("sxb.ui.company.listed_inactive", "NOT LISTED"))
                + "   "
                + session.label("sxb.ui.company.covered_markets", "MARKETS")
                + " "
                + company.coveredMarketIds().size()));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.TEXT,
            session.label("sxb.ui.company.market_cap", "MARKET CAP")
                + " "
                + session.companyMarketCapText(instrumentId, selected.get())
                + "   "
                + session.label("sxb.ui.company.asset_proxy", "COMPANY ASSETS (EST.)")
                + " "
                + session
                    .companyFinancialForDisplay(instrumentId, selected.get())
                    .filter(value -> value.assetBaseMinorUnits().isPresent())
                    .map(value -> session.money(value.assetBaseMinorUnits().getAsLong()))
                    .orElse(session.label("sxb.ui.company.not_available", "N/A"))));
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
            session.label("sxb.ui.company.blockers", "BLOCKERS")
                + " "
                + companyBlockerSummary(company)));
  }

  private String companyLifecycleForSelected(CommittedSnapshotV1 snapshot) {
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(snapshot);
    if (!selected.isPresent()) {
      return session.label("sxb.ui.company.not_available", "N/A");
    }
    CompanyLifecycleStateV1 company =
        session.companyForInstrumentPresentation(selected.get().snapshot().instrumentId());
    return company == null
        ? session.label("sxb.ui.company.not_available", "N/A")
        : session.companyLifecycleText(company.instrumentLifecycle());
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
            session
                .label("sxb.ui.diagnostic.actions", "DIAGNOSTIC ACTIONS")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.BODY,
            TradingFormContentV1.ToneV1.MUTED,
            session.label("sxb.ui.diagnostic.actions_help", "状态详情已集中到主区；这里提供迁移复核、导出和验收动作。")));
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    TradingTerminalSessionController.OPTION_EXPORT_DIAGNOSTICS,
                    session.label("sxb.ui.command.export_diagnostics", "Export diagnostics"),
                    true,
                    false,
                    TradingFormContentV1.ToneV1.INFO,
                    () ->
                        buttonPressed(TradingTerminalSessionController.OPTION_EXPORT_DIAGNOSTICS)),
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
                    TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_REVIEW,
                    companyCatalogMigrationActionLabel(),
                    true,
                    false,
                    migrationPreview.state() == CompanyCatalogMigrationUiPort.StateV1.READY
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : migrationPreview.state() == CompanyCatalogMigrationUiPort.StateV1.BLOCKED
                            ? TradingFormContentV1.ToneV1.WARNING
                            : TradingFormContentV1.ToneV1.INFO,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_COMPANY_MIGRATION_REVIEW)),
                1f,
                120)));
    if (session.testTools.enabled()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              session.label("sxb.ui.test.actions", "ACCEPTANCE")));
      for (TerminalTestToolHost.Action action : session.testTools.actions()) {
        String optionId = TradingTerminalSessionController.OPTION_TEST_PREFIX + action.id();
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
        session.accountActivityMode == AccountActivityMode.FILLS
            ? session.displaySettings.visibleFillLimit()
            : session.accountActivityMode == AccountActivityMode.RISK ? 8 : 40;
    return Math.max(1, tableRowCapacity(height - 50f, 52f, 18f, maximumRows));
  }

  private String accountActivityModeText(AccountActivityMode mode) {
    switch (mode) {
      case LEDGER:
        return session.label("sxb.ui.account.activity.ledger", "LEDGER");
      case FILLS:
        return session.label("sxb.ui.account.activity.fills", "FILLS");
      case RISK:
        return session.label("sxb.ui.account.activity.risk", "RISK EVENTS");
      default:
        throw new IllegalStateException("unknown account activity mode");
    }
  }

  private String ledgerEventText(AccountLedgerEventV1 event) {
    StringBuilder text = new StringBuilder(ledgerEventKindText(event.kind()));
    text.append("  ")
        .append(session.label("sxb.ui.column.game_day", "DAY"))
        .append(' ')
        .append(StarsectorCampaignTime.gameDate(event.gameDay()))
        .append("  ")
        .append(session.label("sxb.ui.orders.fill_tick", "TICK"))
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
          .append(
              session.label("sxb.ui.account.ledger.no_cash_effect", "NO AGGREGATE CASH EFFECT"));
    }
    if (event.instrumentId() != null) {
      text.append("  ").append(session.instrumentDisplayName(event.instrumentId()));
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
    text.append("  ")
        .append(session.label(key, fallback))
        .append(' ')
        .append(session.signedMoney(minorDelta));
    return true;
  }

  private String ledgerEventKindText(LedgerTransactionKind kind) {
    switch (kind) {
      case OPENING_BALANCE:
        return session.label("sxb.ui.ledger.kind.opening_balance", "OPENING BALANCE");
      case DEPOSIT:
        return session.label("sxb.ui.ledger.kind.deposit", "DEPOSIT");
      case WITHDRAWAL:
        return session.label("sxb.ui.ledger.kind.withdrawal", "WITHDRAWAL");
      case CASH_RECLASSIFICATION:
        return session.label("sxb.ui.ledger.kind.cash_reclassification", "CASH TRANSFER");
      case ORDER_RESERVATION:
        return session.label("sxb.ui.ledger.kind.order_reservation", "ORDER RESERVE");
      case TRADE_SETTLEMENT:
        return session.label("sxb.ui.ledger.kind.trade_settlement", "TRADE SETTLEMENT");
      case FEE:
        return session.label("sxb.ui.ledger.kind.fee", "FEE");
      case INTEREST_ACCRUAL:
        return session.label("sxb.ui.ledger.kind.interest_accrual", "INTEREST");
      case BORROW_FEE_ACCRUAL:
        return session.label("sxb.ui.ledger.kind.borrow_fee_accrual", "BORROW FEE");
      case FINANCING_FEE_ACCRUAL:
        return session.label("sxb.ui.ledger.kind.financing_fee_accrual", "FINANCING FEE");
      case DIVIDEND_ACCRUAL:
        return session.label("sxb.ui.ledger.kind.dividend_accrual", "DIVIDEND ACCRUAL");
      case DIVIDEND_PAYMENT:
        return session.label("sxb.ui.ledger.kind.dividend_payment", "DIVIDEND PAYMENT");
      case DEBT_REPAYMENT:
        return session.label("sxb.ui.ledger.kind.debt_repayment", "DEBT REPAYMENT");
      case LOAN_REPAYMENT:
        return session.label("sxb.ui.ledger.kind.loan_repayment", "LOAN REPAYMENT");
      case OBLIGATION_PAYMENT:
        return session.label("sxb.ui.ledger.kind.obligation_payment", "OBLIGATION PAYMENT");
      case LIQUIDATION:
        return session.label("sxb.ui.ledger.kind.liquidation", "LIQUIDATION");
      case TERMINATION_SETTLEMENT:
        return session.label("sxb.ui.ledger.kind.termination_settlement", "TERMINATION");
      case ROUNDING_ADJUSTMENT:
        return session.label("sxb.ui.ledger.kind.rounding_adjustment", "ROUNDING");
      case REVERSAL:
        return session.label("sxb.ui.ledger.kind.reversal", "REVERSAL");
      case LEGACY_MIGRATION:
        return session.label("sxb.ui.ledger.kind.legacy_migration", "LEGACY MIGRATION");
      case GAP_SETTLEMENT:
        return session.label("sxb.ui.ledger.kind.gap_settlement", "GAP SETTLEMENT");
      default:
        return session.label("sxb.ui.ledger.kind.other", "ACCOUNT MOVEMENT");
    }
  }

  private static int tableRowCapacity(
      float height, float fixedHeight, float rowHeight, int maximumRows) {
    return Math.max(
        1,
        TradingListWindowV1.rowCapacity(height, fixedHeight, rowHeight, Math.max(1, maximumRows)));
  }

  private void renderWorkstationCommoditySummary(TooltipMakerAPI ui, float width) {
    ui.setParaSmallOrbitron();
    addFittedPara(
        ui,
        session.productLabel("sxb.ui.commodity.screener", "COMMODITY SCREENER", "商品行情"),
        WORKSTATION_MUTED,
        0f);
    ui.setParaFontDefault();
    if (!session.productQuoteView.isPresent()) {
      addFittedPara(
          ui,
          session.productQuoteReadError == null
              ? session.productLabel(
                  "sxb.ui.commodity.collecting",
                  "Collecting real commodity quotes. No synthetic rows are shown.",
                  "正在收集真实商品报价，不显示合成数据。")
              : session.productQuoteReadError,
          WORKSTATION_MUTED,
          6f);
      return;
    }
    addFittedPara(
        ui,
        session.productQuoteView.get().quotes().size()
            + " "
            + session.productLabel("sxb.ui.commodity.listed", "commodity quotes", "商品报价"),
        WORKSTATION_INFO,
        3f);
    addFittedPara(
        ui,
        String.format(
            Locale.ROOT,
            "%-14s %9s %8s %8s %8s %5s",
            session.productLabel("sxb.ui.commodity.column.name", "NAME", "名称"),
            session.productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK"),
            session.productLabel("sxb.ui.commodity.column.bid", "BID", "买价"),
            session.productLabel("sxb.ui.commodity.column.ask", "ASK", "卖价"),
            session.productLabel("sxb.ui.commodity.mid", "MID", "中间价"),
            session.productLabel("sxb.ui.commodity.column.markets", "MKTS", "市场")),
        WORKSTATION_MUTED,
        5f);
    int count = 0;
    for (ProductQuoteUiProvider.ProductQuoteV1 quote :
        TradingTerminalSessionController.limited(
            session.productQuoteView.get().quotes(),
            session.displaySettings.visibleMarketLimit())) {
      ButtonAPI button =
          ui.addButton(
              session.commodityMarketRowText(quote),
              TradingTerminalSessionController.OPTION_SELECT_COMMODITY_PREFIX
                  + quote.key().optionToken(),
              session.selectedCommodityKey != null
                      && session.selectedCommodityKey.equals(quote.key())
                  ? WORKSTATION_ACCENT
                  : WORKSTATION_TEXT,
              session.selectedCommodityKey != null
                      && session.selectedCommodityKey.equals(quote.key())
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
          session.productLabel(
              "sxb.ui.commodity.empty",
              "No committed commodity quotes are available.",
              "当前没有已提交商品报价。"),
          WORKSTATION_MUTED,
          6f);
    }
  }

  private void renderWorkstationCommodityQuote(TooltipMakerAPI ui, float width) {
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = session.selectedCommodityQuote();
    if (!selected.isPresent()) {
      addFittedPara(
          ui,
          session.productLabel(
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
        session.commodityDisplayName(quote.key())
            + "   "
            + TradingTerminalSessionController.priceText(Price.ofRaw(quote.midRaw())),
        WORKSTATION_ACCENT,
        1f);
    ui.setParaFontDefault();
    addFittedPara(
        ui,
        session.productLabel(
            "sxb.ui.commodity.cash_settlement_note",
            "This is a cash-settled contract. No physical commodity is delivered.",
            "这是现金结算合约，不交付实物商品。"),
        WORKSTATION_INFO,
        4f);
    addFittedPara(
        ui,
        session.productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
            + "  "
            + TradingTerminalSessionController.commodityTickText(quote.gameDay(), quote.tick())
            + "     "
            + session.productLabel("sxb.ui.runtime.bid", "BID", "买价")
            + "  "
            + session.optionalPriceText(quote.bidRaw())
            + "     "
            + session.productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
            + "  "
            + session.optionalPriceText(quote.askRaw())
            + "     "
            + session.productLabel("sxb.ui.commodity.mid", "MID", "中间价")
            + "  "
            + TradingTerminalSessionController.priceText(Price.ofRaw(quote.midRaw())),
        WORKSTATION_TEXT,
        3f);
    addFittedPara(
        ui,
        session.productLabel("sxb.ui.commodity.markets", "MARKETS", "参与市场")
            + "  "
            + quote.marketCount()
            + "     "
            + session.productLabel("sxb.ui.commodity.real_daily_bars", "REAL DAILY BARS", "真实日线")
            + "  "
            + (session.productQuoteView.isPresent()
                ? session.productQuoteView.get().history().size()
                : 0),
        WORKSTATION_TEXT,
        3f);
    addFittedPara(
        ui,
        session.productLabel(
            "sxb.ui.commodity.no_volume",
            "No volume is shown because commodity volume is not available from this quote stream.",
            "该报价流没有可靠成交量，因此不显示成交量。"),
        WORKSTATION_MUTED,
        3f);
    // 预留宽度参数供未来状态徽标使用，保持与股票详情相同的文本截断策略。
    if (width < 300f) {
      addFittedPara(
          ui,
          session.productLabel(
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
    if (!session.isCommodityWorkspaceActive()) {
      buildStockPriceChart(x, y, width, height);
      return;
    }
    boolean compactIndicatorControls = width < 1080f;
    boolean commodityChart = session.isCommodityWorkspaceActive();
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
        String periodText = session.chartQuickPeriodText(period);
        float periodWidth = buttonWidthForText(periodText, 38f);
        addWorkstationButtonAt(
            periodX,
            y + 4f,
            periodWidth,
            22f,
            periodText,
            TradingTerminalSessionController.OPTION_CHART_PERIOD_PREFIX + period.name(),
            session.chartPeriod == period ? WORKSTATION_ACCENT : WORKSTATION_MUTED,
            session.chartPeriod == period ? WORKSTATION_PANEL_ALT : WORKSTATION_PANEL,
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
            session.chartMode == ChartMode.CANDLE
                ? session.label("sxb.ui.chart.candle", "CANDLE")
                : session.label("sxb.ui.chart.line", "LINE"),
            TradingTerminalSessionController.OPTION_CHART_MODE_CYCLE,
            WORKSTATION_INFO,
            true);
    controlsRight =
        addRightAlignedChartControl(
            controlsRight,
            y,
            46f,
            session.label("sxb.ui.chart.follow", "LATEST"),
            TradingTerminalSessionController.OPTION_CHART_FOLLOW,
            session.chartViewport.isAtLatest() ? WORKSTATION_MUTED : WORKSTATION_ACCENT,
            session.chartViewport.canPanNewer());
    controlsRight =
        addRightAlignedChartControl(
            controlsRight,
            y,
            38f,
            session.label("sxb.ui.chart.reset", "RESET"),
            TradingTerminalSessionController.OPTION_CHART_RESET,
            WORKSTATION_MUTED,
            true);
    if (!commodityChart && compactIndicatorControls) {
      controlsRight =
          addRightAlignedChartControl(
              controlsRight,
              y,
              58f,
              session.chartIndicatorText(),
              TradingTerminalSessionController.OPTION_CHART_INDICATOR_CYCLE,
              session.chartIndicator == PriceChartIndicatorV1.NONE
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
              session.chartIndicator == PriceChartIndicatorV1.KDJ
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
              session.chartIndicator == PriceChartIndicatorV1.MACD
                  ? WORKSTATION_ACCENT
                  : WORKSTATION_INFO,
              true);
      controlsRight =
          addRightAlignedChartControl(
              controlsRight,
              y,
              52f,
              session.productLabel("sxb.ui.chart.activity_short", "VOL", "量"),
              TradingTerminalSessionController.OPTION_CHART_VOLUME,
              session.chartVolumeVisible ? WORKSTATION_ACCENT : WORKSTATION_INFO,
              true);
    }
    if (!quickPeriods) {
      addWorkstationButtonAt(
          controlsRight - 54f,
          y + 4f,
          54f,
          22f,
          session.chartPeriodText(),
          TradingTerminalSessionController.OPTION_CHART_PERIOD_CYCLE,
          WORKSTATION_INFO,
          WORKSTATION_PANEL_ALT,
          true);
    }
    TooltipMakerAPI chart =
        addWorkstationElement(x + 12f, y + 26f, Math.max(180f, width - 108f), 36f, false, false);
    String watchlistToggleText =
        commodityChart
            ? session.productLabel("sxb.ui.commodity.chart_real_quote", "REAL QUOTE", "真实报价")
            : session.watchlistInstrumentIds.contains(session.selectedInstrumentId)
                ? session.label("sxb.ui.watchlist.remove", "移除自选")
                : session.label("sxb.ui.watchlist.add", "加入自选");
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
        !commodityChart && session.selectedInstrumentId != null);
    chart.setParaFontDefault();
    if (commodityChart) {
      buildCommodityChartBody(chart, x, y, width, height);
      return;
    }
    if (!session.displaySnapshot().isPresent()) {
      chart.addPara(
          session.label(
              "sxb.ui.runtime.unavailable", "The trading service is temporarily unavailable."),
          WORKSTATION_MUTED,
          6f);
      return;
    }
    CommittedSnapshotV1 current = session.displaySnapshot().get();
    session.ensureSelectedMarket(current);
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(current);
    if (!selected.isPresent()) {
      chart.addPara(
          session.label("sxb.ui.order.no_market", "No committed market is available."),
          WORKSTATION_MUTED,
          6f);
      return;
    }
    String instrumentId = selected.get().snapshot().instrumentId();
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles =
        session.projectedChartCandles(current, instrumentId);
    if (allCandles.isEmpty()) {
      session.chartViewport = session.chartViewport.withTotalPoints(0);
      chart.addPara(
          session.label("sxb.ui.chart.collecting", "Waiting for committed market ticks."),
          WORKSTATION_MUTED,
          4f);
      return;
    }
    session.ensureChartViewport(instrumentId, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session.visibleChartCandles(allCandles);
    PriceChartVerticalBudgetV1 verticalBudget =
        PriceChartVerticalBudgetV1.resolve(
            height,
            session.chartIndicator != PriceChartIndicatorV1.NONE,
            session.chartVolumeVisible);
    PriceChartRenderSeriesV1 renderSeries = session.chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 priceRange = session.chartPriceRange(renderSeries);
    long minimum = priceRange.minimum();
    long maximum = priceRange.maximum();
    boolean flatHistory = renderSeries.minimumRaw() == renderSeries.maximumRaw();
    PriceChartProjectedSeriesV1.CandleV1 headerCandle =
        session.chartHoveredCandleIndex >= 0
                && session.chartHoveredCandleIndex < visibleCandles.size()
            ? visibleCandles.get(session.chartHoveredCandleIndex)
            : visibleCandles.get(visibleCandles.size() - 1);
    Price open =
        Price.ofRaw(
            session.chartHoveredCandleIndex >= 0 ? session.chartHoverOpenRaw : headerCandle.open());
    long displayHigh =
        session.chartHoveredCandleIndex >= 0 ? session.chartHoverHighRaw : headerCandle.high();
    long displayLow =
        session.chartHoveredCandleIndex >= 0 ? session.chartHoverLowRaw : headerCandle.low();
    Price close =
        Price.ofRaw(
            session.chartHoveredCandleIndex >= 0
                ? session.chartHoverCloseRaw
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
            session.chartReadoutText(),
            WORKSTATION_MUTED,
            false);
    if (flatHistory) {
      addWorkstationTextAt(
          x + 24f,
          y + verticalBudget.topInset() + 5f,
          WorkstationTextBudgetV1.availableWidth(width, 148f),
          18f,
          session.label("sxb.ui.chart.flat_history", "当前只有单一或平坦的已提交样本；K 线保持中性显示。"),
          WORKSTATION_MUTED,
          false);
    }
    chartIndicatorLegendLabel =
        addWorkstationTextAt(
            x + 12f,
            y + height - verticalBudget.bottomInset() - 14f,
            Math.max(160f, width - 120f),
            15f,
            session.chartIndicatorLegendText(),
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
    session.workstationChartVisible = true;
    session.workstationChartInstrumentId = instrumentId;
    workstationChartX = x;
    workstationChartY = y;
    session.workstationChartWidth = width;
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
    session.workstationChartVisible = false;
    session.workstationChartInstrumentId = null;
    chartReadoutLabel = null;
    chartIndicatorLegendLabel = null;
    chartAxisLabels = Collections.emptyList();
    chartPriceAxisLabels = Collections.emptyList();
    if (!session.displaySnapshot().isPresent()) {
      installPriceChartView(
          viewWidth,
          createStockPriceChartView(
              viewWidth,
              viewHeight,
              stockPriceChartBuilder(null, actions, watchlistAction)
                  .emptyMessage(
                      session.label(
                          "sxb.ui.runtime.unavailable",
                          "The trading service is temporarily unavailable."))
                  .build()));
      return;
    }
    CommittedSnapshotV1 current = session.displaySnapshot().get();
    session.ensureSelectedMarket(current);
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(current);
    if (!selected.isPresent()) {
      installPriceChartView(
          viewWidth,
          createStockPriceChartView(
              viewWidth,
              viewHeight,
              stockPriceChartBuilder(null, actions, watchlistAction)
                  .emptyMessage(session.label("sxb.ui.order.no_market", "当前没有已提交市场。"))
                  .build()));
      return;
    }
    FillStagedCommitMarketStateV1 market = selected.get();
    String instrumentId = market.snapshot().instrumentId();
    List<PriceChartProjectedSeriesV1.CandleV1> candles =
        session.projectedChartCandles(current, instrumentId);
    if (candles.isEmpty()) {
      session.chartViewport = session.chartViewport.withTotalPoints(0);
      installPriceChartView(
          viewWidth,
          createStockPriceChartView(
              viewWidth,
              viewHeight,
              stockPriceChartBuilder(instrumentId, actions, watchlistAction)
                  .emptyMessage(
                      session.label(
                          "sxb.ui.chart.collecting", "Waiting for committed market ticks."))
                  .build()));
      return;
    }
    session.ensureChartViewport(instrumentId, candles.size());
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays =
        PriceChartOverlayProjectionV1.project(
            instrumentId,
            market.snapshot().dayId(),
            market.snapshot().tick(),
            session.chartOverlayInputs(current, instrumentId));
    PriceChartContentV1 content =
        stockPriceChartBuilder(instrumentId, actions, watchlistAction)
            .candles(candles)
            .overlays(overlays)
            .eventInputs(session.chartEventInputs(current, instrumentId))
            .tradeSummaries(chartTradeSummaries(current, instrumentId))
            .initialViewport(session.chartViewport)
            .initialPriceViewport(session.chartPriceViewport)
            .build();
    installPriceChartView(viewWidth, createStockPriceChartView(viewWidth, viewHeight, content));
  }

  private PriceChartViewV1 createStockPriceChartView(
      int width, int height, PriceChartContentV1 content) {
    PriceChartViewV1 view = new PriceChartViewV1(width, height, content);
    if (session.chartPeriodSlideFrom != null) {
      int previous = chartPeriodToolbarIndex(session.chartPeriodSlideFrom);
      int current = chartPeriodToolbarIndex(session.chartPeriod);
      if (previous >= 0 && current >= 0 && previous != current) {
        view.setLeftSelectionSlide(previous, session.chartPeriodSlideStartNanos);
      }
      session.chartPeriodSlideFrom = null;
      session.chartPeriodSlideStartNanos = Long.MIN_VALUE;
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
    return PriceChartContentV1.builder(priceChartCopy(session.chartIndicator, instrumentId))
        .mode(
            session.chartMode == ChartMode.CANDLE
                ? PriceChartContentV1.ModeV1.CANDLE
                : PriceChartContentV1.ModeV1.LINE)
        .indicator(session.chartIndicator)
        .volumeVisible(session.chartVolumeVisible)
        .actions(actions)
        .watchlistAction(watchlistAction)
        .leftToolbarCaption(session.label("sxb.ui.chart.group.period", "K线周期"))
        .rightToolbarCaption(session.label("sxb.ui.chart.group.controls", "指标 / 显示范围"))
        .helpText(priceChartHelpText())
        .flatHistoryMessage(
            session.label("sxb.ui.chart.flat_history", "当前只有单一或平坦的已提交样本；K 线保持中性显示。"))
        .initialViewport(session.chartViewport)
        .initialPriceViewport(session.chartPriceViewport)
        .listener(
            new PriceChartContentV1.ViewportListenerV1() {

              @Override
              public void changed(
                  PriceChartViewportV1 horizontal,
                  PriceChartPriceViewportV1 vertical,
                  boolean committed) {
                if (!horizontal.equals(session.chartViewport)) {
                  session.chartViewportPreset = null;
                  session.chartViewport = horizontal;
                }
                session.chartPriceViewport = vertical;
              }
            });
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
                TradingTerminalSessionController.OPTION_CHART_PERIOD_PREFIX + period.name(),
                session.chartQuickPeriodText(period),
                true,
                session.chartPeriod == period,
                session.chartPeriod == period
                    ? PriceChartContentV1.ToneV1.ACCENT
                    : PriceChartContentV1.ToneV1.MUTED,
                PriceChartContentV1.AlignmentV1.LEFT,
                () ->
                    buttonPressed(
                        TradingTerminalSessionController.OPTION_CHART_PERIOD_PREFIX
                            + period.name())));
      }
    }
    actions.add(
        priceChartAction(
            TradingTerminalSessionController.OPTION_CHART_MODE_CYCLE,
            session.chartMode == ChartMode.CANDLE
                ? session.label("sxb.ui.chart.candle", "K线")
                : session.label("sxb.ui.chart.line", "折线"),
            true,
            false,
            PriceChartContentV1.ToneV1.INFO,
            PriceChartContentV1.AlignmentV1.RIGHT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_MODE_CYCLE)));
    actions.add(
        priceChartAction(
            TradingTerminalSessionController.OPTION_CHART_FOLLOW,
            session.label("sxb.ui.chart.follow", "最新"),
            session.chartViewport.canPanNewer(),
            session.chartViewport.isAtLatest(),
            session.chartViewport.isAtLatest()
                ? PriceChartContentV1.ToneV1.MUTED
                : PriceChartContentV1.ToneV1.ACCENT,
            PriceChartContentV1.AlignmentV1.RIGHT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_FOLLOW)));
    actions.add(
        chartRangeAction(TradingTerminalSessionController.OPTION_CHART_RANGE_1M, "1M", "1月"));
    actions.add(
        chartRangeAction(TradingTerminalSessionController.OPTION_CHART_RANGE_3M, "3M", "3月"));
    actions.add(
        chartRangeAction(TradingTerminalSessionController.OPTION_CHART_RANGE_1Y, "1Y", "1年"));
    actions.add(
        chartRangeAction(TradingTerminalSessionController.OPTION_CHART_RANGE_ALL, "ALL", "全部"));
    actions.add(
        priceChartAction(
            TradingTerminalSessionController.OPTION_CHART_RESET,
            session.label("sxb.ui.chart.reset", "复位"),
            true,
            false,
            PriceChartContentV1.ToneV1.MUTED,
            PriceChartContentV1.AlignmentV1.RIGHT,
            () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_RESET)));
    boolean compactIndicatorControls = width < 1080f;
    if (compactIndicatorControls) {
      actions.add(
          priceChartAction(
              TradingTerminalSessionController.OPTION_CHART_INDICATOR_CYCLE,
              session.chartIndicatorText(),
              true,
              session.chartIndicator != PriceChartIndicatorV1.NONE,
              session.chartIndicator == PriceChartIndicatorV1.NONE
                  ? PriceChartContentV1.ToneV1.INFO
                  : PriceChartContentV1.ToneV1.ACCENT,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_INDICATOR_CYCLE)));
    } else {
      actions.add(
          priceChartAction(
              TradingTerminalSessionController.OPTION_CHART_KDJ,
              "KDJ",
              true,
              session.chartIndicator == PriceChartIndicatorV1.KDJ,
              session.chartIndicator == PriceChartIndicatorV1.KDJ
                  ? PriceChartContentV1.ToneV1.ACCENT
                  : PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_KDJ)));
      actions.add(
          priceChartAction(
              TradingTerminalSessionController.OPTION_CHART_MACD,
              "MACD",
              true,
              session.chartIndicator == PriceChartIndicatorV1.MACD,
              session.chartIndicator == PriceChartIndicatorV1.MACD
                  ? PriceChartContentV1.ToneV1.ACCENT
                  : PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_MACD)));
      actions.add(
          priceChartAction(
              TradingTerminalSessionController.OPTION_CHART_VOLUME,
              session.productLabel("sxb.ui.chart.activity_short", "VOL", "量"),
              true,
              session.chartVolumeVisible,
              session.chartVolumeVisible
                  ? PriceChartContentV1.ToneV1.ACCENT
                  : PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_VOLUME)));
    }
    if (!quickPeriods) {
      actions.add(
          priceChartAction(
              TradingTerminalSessionController.OPTION_CHART_PERIOD_CYCLE,
              session.chartPeriodText(),
              true,
              false,
              PriceChartContentV1.ToneV1.INFO,
              PriceChartContentV1.AlignmentV1.RIGHT,
              () -> buttonPressed(TradingTerminalSessionController.OPTION_CHART_PERIOD_CYCLE)));
    }
    return actions;
  }

  private PriceChartContentV1.ActionV1 chartRangeAction(
      String id, String englishLabel, String chineseLabel) {
    boolean selected = id.equals(session.chartViewportPreset);
    return priceChartAction(
        id,
        session.productLabel(
            "sxb.ui.chart."
                + id.substring(TradingTerminalSessionController.OPTION_CHART_RANGE_PREFIX.length()),
            englishLabel,
            chineseLabel),
        true,
        selected,
        selected ? PriceChartContentV1.ToneV1.ACCENT : PriceChartContentV1.ToneV1.MUTED,
        PriceChartContentV1.AlignmentV1.RIGHT,
        () -> buttonPressed(id));
  }

  private PriceChartContentV1.ActionV1 priceChartWatchlistAction() {
    if (TradingTerminalSessionController.STOCK_ONLY_PRODUCT_SCOPE
        && session.isCommodityWorkspaceActive()) {
      return null;
    }
    String text =
        session.watchlistInstrumentIds.contains(session.selectedInstrumentId)
            ? session.label("sxb.ui.watchlist.remove", "移除自选")
            : session.label("sxb.ui.watchlist.add", "加入自选");
    return priceChartAction(
        TradingTerminalSessionController.OPTION_WATCHLIST_TOGGLE,
        text,
        session.selectedInstrumentId != null,
        false,
        PriceChartContentV1.ToneV1.INFO,
        PriceChartContentV1.AlignmentV1.RIGHT,
        () -> buttonPressed(TradingTerminalSessionController.OPTION_WATCHLIST_TOGGLE));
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
        return instrumentId == null ? "" : session.instrumentDisplayName(instrumentId);
      }

      @Override
      public String periodLabel() {
        return session.chartPeriodText();
      }

      @Override
      public String openLabel() {
        return session.productLabel("sxb.ui.chart.open_short", "O", "开");
      }

      @Override
      public String highLabel() {
        return session.productLabel("sxb.ui.chart.high_short", "H", "高");
      }

      @Override
      public String lowLabel() {
        return session.productLabel("sxb.ui.chart.low_short", "L", "低");
      }

      @Override
      public String closeLabel() {
        return session.productLabel("sxb.ui.chart.close_short", "C", "收");
      }

      @Override
      public String volumeLabel() {
        return session.productLabel("sxb.ui.chart.volume_short", "VOL", "量");
      }

      @Override
      public String previousCloseLabel() {
        return session.productLabel("sxb.ui.chart.previous_close", "PREV", "昨收");
      }

      @Override
      public String tradeProfitLabel() {
        return session.productLabel("sxb.ui.chart.trade_profit", "PnL", "盈亏");
      }

      @Override
      public String tradeHoldingLabel() {
        return session.productLabel("sxb.ui.chart.trade_holding", "QTY", "持仓");
      }

      @Override
      public String axisPercentLabel(long referenceRaw, long priceRaw) {
        if (referenceRaw <= 0L) {
          return "-";
        }
        return TradingTerminalSessionController.priceChangePercent(
            Price.ofRaw(referenceRaw), Price.ofRaw(priceRaw));
      }

      @Override
      public String tradePnlLabel(long realizedPnlMinorUnits) {
        return session.signedMoney(realizedPnlMinorUnits);
      }

      @Override
      public String tradeReturnLabel(long realizedPnlMinorUnits, long costMinorUnits) {
        return TradingTerminalSessionController.signedReturnPercent(
            realizedPnlMinorUnits, costMinorUnits);
      }

      @Override
      public String tradeQuantityLabel(long quantityUnits) {
        return String.format(Locale.ROOT, "%,d", quantityUnits)
            + " "
            + session.productLabel("sxb.ui.position.shares", "shares", "股");
      }

      @Override
      public String tradeMoreLabel(int count) {
        return String.format(
            Locale.ROOT, session.label("sxb.ui.chart.more_trades", "+%d 笔"), count);
      }

      @Override
      public String tradeLaneLabel() {
        return session.productLabel("sxb.ui.chart.trade_lane", "ROUND TRIPS", "回合泳道");
      }

      @Override
      public String tradeLaneCountLabel(int count) {
        return String.format(
            Locale.ROOT, session.label("sxb.ui.chart.trade_lane_count", "%d 笔"), count);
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
                session.productLabel("sxb.ui.chart.volume_short", "VOL", "量") + " ",
                PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                volumeValueLabel(frame.headerCandle().volumeUnits()),
                PriceChartContentV1.ToneV1.TEXT));
        parts.add(new PriceChartContentV1.LabelPartV1("   MA5 ", PriceChartContentV1.ToneV1.MA5));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.optionalVolumeValue(
                    frame.volumeMovingAverage5Units()),
                PriceChartContentV1.ToneV1.MA5));
        parts.add(new PriceChartContentV1.LabelPartV1("   MA10 ", PriceChartContentV1.ToneV1.MA10));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.optionalVolumeValue(
                    frame.volumeMovingAverage10Units()),
                PriceChartContentV1.ToneV1.MA10));
        return parts;
      }

      @Override
      public String ohlcHeader(PriceChartContentV1.FrameV1 frame) {
        if (frame == null) {
          return "";
        }
        return TradingTerminalSessionController.campaignDateText(frame.headerCandle().endDayId())
            + "  "
            + session.label("sxb.ui.chart.open", "开盘")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerOpen()))
            + "  "
            + session.label("sxb.ui.chart.high", "最高")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerHigh()))
            + "  "
            + session.label("sxb.ui.chart.low", "最低")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerLow()))
            + "  "
            + session.label("sxb.ui.chart.close", "最新")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerClose()))
            + "  "
            + TradingTerminalSessionController.priceChangePercent(
                Price.ofRaw(frame.headerOpen()), Price.ofRaw(frame.headerClose()));
      }

      @Override
      public String readout(PriceChartContentV1.FrameV1 frame) {
        PriceChartRenderSeriesV1 series = frame.renderSeries();
        return new StringBuilder("MA5 ")
            .append(
                TradingTerminalSessionController.lastIndicatorValue(series.movingAverage5(), true))
            .append("   MA10 ")
            .append(
                TradingTerminalSessionController.lastIndicatorValue(series.movingAverage10(), true))
            .append("   MA20 ")
            .append(
                TradingTerminalSessionController.lastIndicatorValue(series.movingAverage20(), true))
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
              + TradingTerminalSessionController.lastIndicatorValue(series.macd().dif(), true)
              + "   DEA "
              + TradingTerminalSessionController.lastIndicatorValue(series.macd().dea(), true)
              + "   HIST "
              + TradingTerminalSessionController.lastIndicatorValue(
                  series.macd().histogram(), true);
        }
        if (indicator == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
          return "KDJ(9,3,3)  K "
              + TradingTerminalSessionController.lastIndicatorValue(series.kdj().k(), false)
              + "   D "
              + TradingTerminalSessionController.lastIndicatorValue(series.kdj().d(), false)
              + "   J "
              + TradingTerminalSessionController.lastIndicatorValue(series.kdj().j(), false);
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
                TradingTerminalSessionController.campaignDateText(frame.headerCandle().endDayId())
                    + "  ",
                PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                session.label("sxb.ui.chart.open", "开盘") + " ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerOpen())) + "  ",
                changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                session.label("sxb.ui.chart.high", "最高") + " ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerHigh())) + "  ",
                changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                session.label("sxb.ui.chart.low", "最低") + " ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerLow())) + "  ",
                changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                session.label("sxb.ui.chart.close", "最新") + " ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.priceText(Price.ofRaw(frame.headerClose())) + "  ",
                changeTone));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                TradingTerminalSessionController.priceChangePercent(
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
                "MA5 "
                    + TradingTerminalSessionController.lastIndicatorValue(
                        series.movingAverage5(), true),
                PriceChartContentV1.ToneV1.MA5));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "   MA10 "
                    + TradingTerminalSessionController.lastIndicatorValue(
                        series.movingAverage10(), true),
                PriceChartContentV1.ToneV1.MA10));
        parts.add(
            new PriceChartContentV1.LabelPartV1(
                "   MA20 "
                    + TradingTerminalSessionController.lastIndicatorValue(
                        series.movingAverage20(), true),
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
                  "DIF "
                      + TradingTerminalSessionController.lastIndicatorValue(
                          series.macd().dif(), true)
                      + "   ",
                  PriceChartContentV1.ToneV1.MA5));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "DEA "
                      + TradingTerminalSessionController.lastIndicatorValue(
                          series.macd().dea(), true)
                      + "   ",
                  PriceChartContentV1.ToneV1.MA10));
          PriceChartContentV1.ToneV1 histTone =
              chartChangeTone(lastRawValue(series.macd().histogram()));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "MACD "
                      + TradingTerminalSessionController.lastIndicatorValue(
                          series.macd().histogram(), true),
                  histTone));
          return parts;
        }
        if (indicator == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "KDJ(9,3,3)  ", PriceChartContentV1.ToneV1.MUTED));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "K "
                      + TradingTerminalSessionController.lastIndicatorValue(series.kdj().k(), false)
                      + "   ",
                  PriceChartContentV1.ToneV1.MA5));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "D "
                      + TradingTerminalSessionController.lastIndicatorValue(series.kdj().d(), false)
                      + "   ",
                  PriceChartContentV1.ToneV1.MA10));
          parts.add(
              new PriceChartContentV1.LabelPartV1(
                  "J "
                      + TradingTerminalSessionController.lastIndicatorValue(
                          series.kdj().j(), false),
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
        return session.productLabel("sxb.ui.chart.volume_short", "VOL", "量")
            + " "
            + volumeValueLabel(frame.headerCandle().volumeUnits());
      }

      @Override
      public String priceLabel(long raw) {
        return TradingTerminalSessionController.priceText(Price.ofRaw(raw));
      }

      @Override
      public String dateLabel(long dayId, long tick) {
        return TradingTerminalSessionController.campaignDateText(dayId);
      }

      @Override
      public String overlayLabel(PriceChartOverlayProjectionV1.Kind kind, long priceRaw) {
        String name;
        switch (kind) {
          case CURRENT_PRICE:
            name = session.label("sxb.ui.chart.overlay.latest", "最新");
            break;
          case POSITION_COST:
            name = session.label("sxb.ui.chart.overlay.cost", "持仓均价");
            break;
          case LIQUIDATION:
            name = session.label("sxb.ui.chart.overlay.liquidation", "强平");
            break;
          case STOP_TRIGGER:
            name = session.label("sxb.ui.chart.overlay.stop", "止损");
            break;
          case TAKE_PROFIT:
            name = session.label("sxb.ui.chart.overlay.take_profit", "止盈");
            break;
          case LIMIT_BUY:
            name = session.label("sxb.ui.chart.overlay.limit_buy", "限价买");
            break;
          case LIMIT_SELL:
            name = session.label("sxb.ui.chart.overlay.limit_sell", "限价卖");
            break;
          default:
            return "";
        }
        return name + " " + TradingTerminalSessionController.priceText(Price.ofRaw(priceRaw));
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
    return session.chartPeriodText()
        + "  |  "
        + session.label("sxb.ui.chart.help", "Ctrl+滚轮 双轴 · Shift+滚轮 X轴 · 滚轮 Y轴 · 拖动");
  }

  /** 商品图表只消费 Rust 已提交日线；没有日线时显示收集状态并保持空白。 */
  private void buildCommodityChartBody(
      TooltipMakerAPI chart, float x, float y, float width, float height) {
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = session.selectedCommodityQuote();
    if (!selected.isPresent()) {
      chart.addPara(
          session.productQuoteReadError == null
              ? session.productLabel(
                  "sxb.ui.commodity.collecting",
                  "Collecting real commodity quotes. No synthetic chart is shown.",
                  "正在收集真实商品报价，不显示合成图表。")
              : session.productQuoteReadError,
          WORKSTATION_MUTED,
          4f);
      session.workstationChartVisible = false;
      session.workstationChartInstrumentId = null;
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 quote = selected.get();
    String chartIdentity = "commodity:" + quote.key().identity();
    addFittedPara(
        chart,
        session.commodityDisplayName(quote.key())
            + "  "
            + TradingTerminalSessionController.commodityTickText(quote.gameDay(), quote.tick())
            + "     "
            + session.productLabel("sxb.ui.commodity.chart_real_quote", "REAL QUOTE", "真实报价"),
        WORKSTATION_TEXT,
        0f);
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles =
        session.projectedCommodityCandles(quote.key());
    if (allCandles.isEmpty()) {
      session.chartViewport = session.chartViewport.withTotalPoints(0);
      chart.addPara(
          session.productLabel(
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
              session.productLabel("sxb.ui.commodity.chart_zero_bars", "DAILY BARS 0", "日线 0"),
              WORKSTATION_MUTED,
              false);
      chartIndicatorLegendLabel = null;
      chartAxisLabels = Collections.emptyList();
      session.workstationChartVisible = false;
      session.workstationChartInstrumentId = null;
      return;
    }
    session.ensureChartViewport(chartIdentity, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session.visibleChartCandles(allCandles);
    if (visibleCandles.isEmpty()) {
      session.workstationChartVisible = false;
      session.workstationChartInstrumentId = null;
      return;
    }
    PriceChartVerticalBudgetV1 verticalBudget =
        PriceChartVerticalBudgetV1.resolve(height, false, false);
    PriceChartRenderSeriesV1 series = session.chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 priceRange = session.chartPriceRange(series);
    long minimum = priceRange.minimum();
    long maximum = priceRange.maximum();
    PriceChartProjectedSeriesV1.CandleV1 latest = allCandles.get(allCandles.size() - 1);
    Price open =
        session.chartHoveredCandleIndex >= 0
            ? Price.ofRaw(session.chartHoverOpenRaw)
            : Price.ofRaw(latest.open());
    long displayHigh =
        session.chartHoveredCandleIndex >= 0 ? session.chartHoverHighRaw : latest.high();
    long displayLow =
        session.chartHoveredCandleIndex >= 0 ? session.chartHoverLowRaw : latest.low();
    Price close =
        session.chartHoveredCandleIndex >= 0
            ? Price.ofRaw(session.chartHoverCloseRaw)
            : Price.ofRaw(latest.close());
    PriceChartProjectedSeriesV1.CandleV1 headerCandle =
        session.chartHoveredCandleIndex >= 0
                && session.chartHoveredCandleIndex < visibleCandles.size()
            ? visibleCandles.get(session.chartHoveredCandleIndex)
            : latest;
    addFittedPara(
        chart,
        TradingTerminalSessionController.campaignDateText(headerCandle.endDayId())
            + "  "
            + session.label("sxb.ui.chart.open", "OPEN")
            + " "
            + TradingTerminalSessionController.priceText(open)
            + "   "
            + session.label("sxb.ui.chart.high", "HIGH")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(displayHigh))
            + "   "
            + session.label("sxb.ui.chart.low", "LOW")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(displayLow))
            + "   "
            + session.label("sxb.ui.chart.close", "LAST")
            + " "
            + TradingTerminalSessionController.priceText(close)
            + "   "
            + TradingTerminalSessionController.priceChangePercent(open, close)
            + "   "
            + session.productLabel("sxb.ui.commodity.daily_bars", "DAILY BARS", "日线")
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
            session.chartReadoutText(),
            WORKSTATION_MUTED,
            false);
    chartIndicatorLegendLabel =
        addWorkstationTextAt(
            x + 12f,
            y + height - verticalBudget.bottomInset() - 14f,
            Math.max(160f, width - 120f),
            15f,
            session.chartIndicatorLegendText(),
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
    session.workstationChartVisible = true;
    session.workstationChartInstrumentId = chartIdentity;
    workstationChartX = x;
    workstationChartY = y;
    session.workstationChartWidth = width;
    workstationChartHeight = height;
  }

  private void buildWorkstationTicket(float x, float y, float width, float height) {
    clearStaleInspectorView();
    clearTradingInspectorView();
    if (session.isCommodityWorkspaceActive()) {
      buildCommodityTicket(x, y, width, height);
      return;
    }
    Optional<CommittedSnapshotV1> displayed = session.displaySnapshot();
    if (!displayed.isPresent()) {
      TooltipMakerAPI ticket = addWorkstationElement(x, y, width, height, false, false);
      ticket.addPara(
          session.label(
              "sxb.ui.order.runtime_unavailable",
              "The trading service is temporarily unavailable."),
          WORKSTATION_ACCENT,
          10f);
      return;
    }
    CommittedSnapshotV1 current = displayed.get();
    if (session.isRuntimeViewStale()) {
      buildStaleInspectorView(width, height, current);
      return;
    }
    if (session.navigation.current() == WorkspaceId.MARKETS) {
      buildMarketInspectorView(width, height, current);
      return;
    }
    if (isSecondaryWorkspace(session.navigation.current())) {
      buildSecondaryWorkspaceSide(session.navigation.current(), x, y, width, height, current);
      return;
    }
    Optional<FillStagedCommitMarketStateV1> market = session.selectedMarket(current);
    if (!market.isPresent()) {
      TooltipMakerAPI ticket = addWorkstationElement(x, y, width, height, false, false);
      ticket.addPara(
          session.label("sxb.ui.order.no_market", "No committed market is available."),
          WORKSTATION_MUTED,
          10f);
      return;
    }
    if (session.navigation.current() == WorkspaceId.ACCOUNT) {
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
        session.productLabel("sxb.ui.commodity.ticket.title", "COMMODITY DETAIL", "商品详情"),
        WORKSTATION_MUTED,
        0f);
    ticket.setParaFontDefault();
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = session.selectedCommodityQuote();
    if (!selected.isPresent()) {
      ticket.addPara(
          session.productQuoteReadError == null
              ? session.productLabel(
                  "sxb.ui.commodity.collecting", "Collecting real commodity quotes.", "正在收集真实商品报价。")
              : session.productQuoteReadError,
          WORKSTATION_ACCENT,
          8f);
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 quote = selected.get();
    ticket.addPara(session.commodityDisplayName(quote.key()), WORKSTATION_ACCENT, 1f);
    ticket.addPara(
        session.productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
            + "  "
            + TradingTerminalSessionController.commodityTickText(quote.gameDay(), quote.tick())
            + "\n"
            + session.productLabel("sxb.ui.runtime.bid", "BID", "买价")
            + "  "
            + session.optionalPriceText(quote.bidRaw())
            + "   "
            + session.productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
            + "  "
            + session.optionalPriceText(quote.askRaw())
            + "\n"
            + session.productLabel("sxb.ui.commodity.mid", "MID", "中间价")
            + "  "
            + TradingTerminalSessionController.priceText(Price.ofRaw(quote.midRaw())),
        WORKSTATION_TEXT,
        4f);
    ticket.addPara(
        session.productLabel("sxb.ui.commodity.quantity", "QUANTITY", "数量")
            + "  "
            + session.commodityQuantityDraft
            + "   "
            + session.productLabel("sxb.ui.commodity.mode", "MODE", "模式")
            + "  "
            + session.productLabel("sxb.ui.commodity.cash_settled", "CASH-SETTLED", "现金结算"),
        WORKSTATION_MUTED,
        4f);
    Optional<LiveRuntimeClientV1.CommodityBookPositionV1> position =
        session.selectedCommodityPosition();
    if (position.isPresent()) {
      LiveRuntimeClientV1.CommodityCashContractViewV1 contract = position.get().contract();
      ticket.addPara(
          session.productLabel("sxb.ui.commodity.position", "LONG POSITION", "多头持仓")
              + "  "
              + position.get().quantity().units()
              + "  "
              + session.productLabel("sxb.ui.commodity.entry", "ENTRY", "开仓")
              + "  "
              + TradingTerminalSessionController.priceText(position.get().entryPrice())
              + "  "
              + session.productLabel("sxb.ui.commodity.expiry", "EXPIRY", "到期")
              + "  "
              + StarsectorCampaignTime.gameDate(contract.expiryGameDay())
              + "  "
              + session.productLabel("sxb.ui.commodity.multiplier", "MULT", "乘数")
              + "  "
              + contract.multiplierUnits().units(),
          WORKSTATION_TEXT,
          5f);
    } else if (session.commodityBookReadError != null) {
      ticket.addPara(session.commodityBookReadError, WORKSTATION_MUTED, 5f);
    }
    if (session.commodityPreview.isPresent()) {
      LiveRuntimeClientV1.CommodityTradePreviewV1 preview = session.commodityPreview.get();
      ticket.addPara(
          (session.commodityPreviewClose
                  ? session.productLabel(
                      "sxb.ui.commodity.close_preview", "FIFO CLOSE PREVIEW", "FIFO 平仓预览")
                  : session.productLabel(
                      "sxb.ui.commodity.open_preview", "LONG OPEN PREVIEW", "多头开仓预览"))
              + "  "
              + session.productLabel("sxb.ui.commodity.notional", "NOTIONAL", "名义金额")
              + " "
              + session.money(preview.notional().minorUnits())
              + "\n"
              + session.productLabel("sxb.ui.commodity.fee", "FEE", "手续费")
              + " "
              + session.money(preview.fee().minorUnits())
              + "   "
              + session.productLabel("sxb.ui.commodity.margin_delta", "MARGIN", "保证金变化")
              + " "
              + session.signedMoney(preview.marginDelta().minorUnits())
              + "\n"
              + session.productLabel("sxb.ui.commodity.cash_delta", "CASH", "现金变化")
              + " "
              + session.signedMoney(preview.cashDelta().minorUnits())
              + "   "
              + session.productLabel("sxb.ui.commodity.realized_pnl", "P&L", "已实现盈亏")
              + " "
              + session.signedMoney(preview.realizedPnl().minorUnits())
              + "\n"
              + session.productLabel("sxb.ui.commodity.required_cash", "REQUIRED CASH", "所需现金")
              + " "
              + session.money(preview.requiredCash().minorUnits())
              + "   "
              + (preview.sufficientCash()
                  ? session.productLabel("sxb.ui.commodity.sufficient", "AVAILABLE", "充足")
                  : session.productLabel("sxb.ui.commodity.insufficient", "INSUFFICIENT", "不足")),
          WORKSTATION_INFO,
          5f);
      ticket.addButton(
          session.productLabel("sxb.ui.commodity.confirm_action", "CONFIRM", "确认"),
          TradingTerminalSessionController.OPTION_COMMODITY_CONFIRM,
          session.directionBuy,
          new Color(24, 48, 34),
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
      ticket.addButton(
          session.productLabel("sxb.ui.commodity.cancel_action", "CANCEL REVIEW", "取消复核"),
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
          session.productLabel("sxb.ui.commodity.edit_quantity", "EDIT QUANTITY", "编辑数量"),
          TradingTerminalSessionController.OPTION_COMMODITY_QUANTITY_EDIT,
          WORKSTATION_ACCENT,
          WORKSTATION_PANEL_ALT,
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
      ticket.addButton(
          session.productLabel("sxb.ui.commodity.preview_open", "PREVIEW LONG OPEN", "预览多头开仓"),
          TradingTerminalSessionController.OPTION_COMMODITY_PREVIEW_OPEN,
          session.directionBuy,
          new Color(24, 48, 34),
          Alignment.LMID,
          CutStyle.NONE,
          Math.max(100f, width - 18f),
          22f,
          2f);
      if (position.isPresent()) {
        ticket.addButton(
            session.productLabel(
                "sxb.ui.commodity.preview_close", "PREVIEW FIFO CLOSE", "预览 FIFO 平仓"),
            TradingTerminalSessionController.OPTION_COMMODITY_PREVIEW_CLOSE,
            session.directionSell,
            new Color(48, 24, 25),
            Alignment.LMID,
            CutStyle.NONE,
            Math.max(100f, width - 18f),
            22f,
            2f);
      }
    }
    if (session.commodityActionMessage != null) {
      ticket.addPara(
          session.commodityActionMessage,
          session.commodityActionMessageError ? session.directionSell : WORKSTATION_MUTED,
          5f);
    }
    ticket.addPara(
        session.productLabel(
            "sxb.ui.commodity.cash_settlement_note",
            "This is a cash-settled contract. No physical commodity is delivered.",
            "这是现金结算合约，不交付实物商品。"),
        WORKSTATION_MUTED,
        4f);
    ticket.addPara(
        session.productLabel(
            "sxb.ui.commodity.no_volume",
            "No volume is displayed for this quote stream.",
            "该报价流不显示成交量。"),
        WORKSTATION_MUTED,
        4f);
    if (width < 260f) {
      ticket.addPara(
          session.productLabel(
              "sxb.ui.commodity.compact_hint",
              "Select another commodity from the market list.",
              "请从商品列表选择其他商品。"),
          WORKSTATION_MUTED,
          4f);
    }
  }

  private void buildTradeTicket(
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
              session.orderQuantityDraft);
    } catch (IllegalArgumentException ignored) {
      // 草稿无效时只禁用主操作，不在布局阶段抛错。
    }
    Optional<OrderTicketQuantityProjectionV1.EstimateV1> cashReservation =
        session.cashReservationEstimate(market, ticketQuantity);
    boolean insufficientCashForTicket =
        cashReservation.isPresent()
            && cashReservation.get().totalMinorUnits()
                > session.ticketSpendableCashMinorUnits(current);
    session.ensureTicketQuantityLot(market);
    session.ensureMarginPreviewForTicket(current, market);
    boolean marginEligible =
        session.tradingSettings.marginLongEnabled()
            && session.ticketSide == TicketSide.BUY
            && session.ticketMode != TicketMode.STOP
            && session.ticketFinancing != TicketFinancing.SHORT_CLOSE;
    List<TradingFormContentV1.BlockV1> blocks = new ArrayList<TradingFormContentV1.BlockV1>();
    if (!compactHeight) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.MUTED,
              session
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
                session.instrumentDisplayName(instrumentId),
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
            session.label("sxb.ui.runtime.bid", "BID")
                + " "
                + TradingTerminalSessionController.priceText(market.snapshot().bid())
                + "  "
                + session.label("sxb.ui.runtime.ask", "ASK")
                + " "
                + TradingTerminalSessionController.priceText(market.snapshot().ask())
                + "  "
                + session.label("sxb.ui.runtime.spread", "SPREAD")
                + " "
                + TradingTerminalSessionController.bidAskSpreadText(market)
                + "  "
                + (marginEligible && session.ticketFinancing == TicketFinancing.MARGIN_LONG
                    ? session.label("sxb.ui.runtime.available_margin", "可用保证金")
                        + " "
                        + session.ticketAvailableMarginText(current)
                    : session.label("sxb.ui.runtime.cash_free", "可用现金")
                        + " "
                        + session.ticketSpendableCashText(current))));
    if (marginEligible && session.ticketFinancing == TicketFinancing.MARGIN_LONG) {
      long maximumBuyQuantity =
          TradingTerminalSessionController.boundedMaximumBuyQuantity(
              session.ticketMarginPreview == null
                  ? 0L
                  : session.ticketMarginPreview.maxBuyQuantity().units(),
              session.activeLotSize());
      String marginLine =
          session.ticketMarginPreview == null
              ? session.label("sxb.ui.runtime.reserved", "Reserved")
                  + " "
                  + session.money(current.account().orderReserved().minorUnits())
              : session.label("sxb.ui.ticket.initial_margin", "IM")
                  + " "
                  + session.money(session.ticketMarginPreview.estimatedInitialMargin().minorUnits())
                  + "  "
                  + session.label("sxb.ui.ticket.max_buy", "MAX")
                  + " "
                  + maximumBuyQuantity
                  + "  "
                  + session.label("sxb.ui.ticket.liquidation", "LIQ")
                  + " "
                  + session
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
              session.label("sxb.ui.runtime.reserved", "Reserved")
                  + " "
                  + session.money(current.account().orderReserved().minorUnits())));
    }
    int quoteEnd = blocks.size();
    blocks.add(
        TradingFormContentV1.row(
            30,
            5,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-buy",
                    session.label("sxb.ui.ticket.long", "Long"),
                    true,
                    session.ticketSide == TicketSide.BUY,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_BUY)),
                1f),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-sell",
                    session.label("sxb.ui.ticket.short", "Short"),
                    session.tradingSettings.shortSellingEnabled(),
                    session.ticketSide == TicketSide.SELL,
                    TradingFormContentV1.ToneV1.NEGATIVE,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_SELL)),
                1f)));
    MarginLeverageV1 effectiveLeverage = session.effectiveTicketMarginLeverage();
    String financingText;
    if (session.ticketFinancing == TicketFinancing.SHORT_OPEN) {
      financingText = session.label("sxb.ui.ticket.financing.short", "SHORT");
    } else if (session.ticketFinancing == TicketFinancing.SHORT_CLOSE) {
      financingText = session.label("sxb.ui.ticket.financing.cover", "COVER");
    } else if (marginEligible && session.ticketFinancing == TicketFinancing.MARGIN_LONG) {
      financingText =
          session.label("sxb.ui.ticket.financing.margin", "MARGIN")
              + " "
              + TradingTerminalSessionController.marginLeverageText(effectiveLeverage);
    } else {
      financingText = session.label("sxb.ui.ticket.financing.cash", "CASH");
    }
    if (marginEligible && session.ticketFinancing == TicketFinancing.MARGIN_LONG) {
      int leverageMinimum = MarginLeverageV1.MIN_HALF_UNITS;
      int leverageMaximum = session.tradingSettings.maximumMarginLeverageHalfUnits();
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
                      marginEligible || session.ticketFinancing == TicketFinancing.MARGIN_LONG,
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
                    session.label("sxb.ui.ticket.order_type", "TYPE"),
                    0.8f,
                    36,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-mode-market",
                    session.label("sxb.ui.ticket.market", "Market"),
                    true,
                    session.ticketMode == TicketMode.MARKET,
                    session.ticketMode == TicketMode.MARKET
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () ->
                        buttonPressed(TradingTerminalSessionController.OPTION_TICKET_MODE_MARKET)),
                1f),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-mode-limit",
                    session.label("sxb.ui.ticket.limit", "Limit"),
                    true,
                    session.ticketMode == TicketMode.LIMIT,
                    session.ticketMode == TicketMode.LIMIT
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_MODE_LIMIT)),
                1f)));
    String quantityBeforeEdit = session.orderQuantityDraft;
    blocks.add(
        TradingFormContentV1.row(
            compactButtonHeight,
            4,
            TradingFormContentV1.textCell(
                    TradingFormContentV1.TextRoleV1.CAPTION,
                    TradingFormContentV1.ToneV1.MUTED,
                    session.label("sxb.ui.orders.quantity", "QTY"),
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
                    session.orderQuantityDraft,
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    true,
                    new TradingFormContentV1.TextInputListenerV1() {

                      @Override
                      public void changed(String value) {
                        session.orderQuantityDraft = value == null ? "" : value;
                      }

                      @Override
                      public void submitted(String value) {
                        session.commitInlineQuantity(value, quantityBeforeEdit);
                      }

                      @Override
                      public void cancelled() {
                        session.cancelInlineDraft(
                            () -> session.orderQuantityDraft = quantityBeforeEdit);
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
                    session.label("sxb.ui.ticket.max", "MAX"),
                    true,
                    false,
                    TradingFormContentV1.ToneV1.MUTED,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_TICKET_FILL_QUANTITY)),
                1f,
                120)));
    if (session.ticketMode != TicketMode.MARKET) {
      if (session.orderPriceDraft == null || session.orderPriceDraft.isEmpty()) {
        session.orderPriceDraft =
            TradingTerminalSessionController.priceText(session.defaultConditionalPrice(market));
      }
      String priceBeforeEdit = session.orderPriceDraft;
      blocks.add(
          TradingFormContentV1.row(
              compactButtonHeight,
              4,
              TradingFormContentV1.textCell(
                      TradingFormContentV1.TextRoleV1.CAPTION,
                      TradingFormContentV1.ToneV1.MUTED,
                      session.ticketMode == TicketMode.LIMIT
                          ? session.label("sxb.ui.workstation.limit_price", "LIMIT")
                          : session.label("sxb.ui.workstation.trigger_price", "TRIGGER"),
                      0.9f,
                      48,
                      UiTextAlignment.LEFT)
                  .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
              TradingFormContentV1.textFieldCell(
                  new TradingFormContentV1.TextInputSpecV1(
                      "ticket-price-input",
                      session.orderPriceDraft,
                      "0.00",
                      TextInputStateV1.ModeV1.POSITIVE_DECIMAL,
                      true,
                      new TradingFormContentV1.TextInputListenerV1() {

                        @Override
                        public void changed(String value) {
                          session.orderPriceDraft = value == null ? "" : value;
                        }

                        @Override
                        public void submitted(String value) {
                          session.commitInlinePrice(value, priceBeforeEdit);
                        }

                        @Override
                        public void cancelled() {
                          session.cancelInlineDraft(
                              () -> session.orderPriceDraft = priceBeforeEdit);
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
                      session.label("sxb.ui.ticket.last", "LAST"),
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
                    session.label("sxb.ui.ticket.execution", "执行"),
                    0.72f,
                    36,
                    UiTextAlignment.LEFT)
                .withFixedWidth(TradingWorkstationMetricsV1.FORM_LABEL_WIDTH),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-execution-auto",
                    session.label("sxb.ui.ticket.auto_batch_short", "智能执行"),
                    session.ticketMode != TicketMode.STOP,
                    session.ticketAutoBatch,
                    session.ticketAutoBatch
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_AUTO_BATCH)),
                1f,
                42),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-execution-day",
                    session.label("sxb.ui.ticket.tif.day", "DAY"),
                    true,
                    !session.ticketAutoBatch && session.orderTimeInForce == TimeInForce.DAY,
                    !session.ticketAutoBatch && session.orderTimeInForce == TimeInForce.DAY
                        ? TradingFormContentV1.ToneV1.ACCENT
                        : TradingFormContentV1.ToneV1.MUTED,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_TIF_DAY)),
                1f,
                38),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "ticket-execution-gtc",
                    session.label("sxb.ui.ticket.tif.gtc", "GTC"),
                    true,
                    !session.ticketAutoBatch && session.orderTimeInForce == TimeInForce.GTC,
                    !session.ticketAutoBatch && session.orderTimeInForce == TimeInForce.GTC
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
                marginEligible && session.ticketFinancing == TicketFinancing.MARGIN_LONG
                    ? session.label("sxb.ui.runtime.available_margin", "可用保证金")
                        + " "
                        + session.ticketAvailableMarginText(current)
                    : session.label("sxb.ui.runtime.cash_free", "可用现金")
                        + " "
                        + session.ticketSpendableCashText(current),
                1f,
                80,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.INFO,
                session.label("sxb.ui.workstation.estimated_value", "预计成交额")
                    + " "
                    + session.estimatedTicketValue(market),
                1f,
                80,
                UiTextAlignment.LEFT)));
    String secondarySummary;
    if (marginEligible && session.ticketFinancing == TicketFinancing.MARGIN_LONG) {
      secondarySummary =
          session.label("sxb.ui.ticket.initial_margin", "保证金")
              + " "
              + (session.ticketMarginPreview == null
                  ? "-"
                  : session.money(
                      session.ticketMarginPreview.estimatedInitialMargin().minorUnits()))
              + "   "
              + session.label("sxb.ui.ticket.liquidation", "强平")
              + " "
              + (session.ticketMarginPreview == null
                  ? "-"
                  : session
                      .ticketMarginPreview
                      .estimatedLiquidationPrice()
                      .map(TradingTerminalSessionController::priceText)
                      .orElse("-"));
    } else {
      secondarySummary =
          session.label("sxb.ui.ticket.financing", "融资")
              + " "
              + (session.ticketFinancing == TicketFinancing.CASH
                  ? session.label("sxb.ui.ticket.financing.cash", "现金")
                  : session.ticketFinancing == TicketFinancing.SHORT_OPEN
                      ? session.label("sxb.ui.ticket.open_short", "开空")
                      : session.label("sxb.ui.ticket.cover_short", "回补"));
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
              session.label(
                  "sxb.ui.ticket.auto_batch_active", "智能委托 %d 笔 · 剩余 %s 股 · 冻结 %s；先撤销再加单"),
              activeBatches.size(),
              Long.toString(remaining),
              session.money(current.account().orderReserved().minorUnits()));
    } else if (insufficientCashForTicket) {
      long spendableCash = session.ticketSpendableCashMinorUnits(current);
      long shortfall;
      try {
        shortfall = Math.subtractExact(cashReservation.get().totalMinorUnits(), spendableCash);
      } catch (ArithmeticException overflow) {
        shortfall = Long.MAX_VALUE;
      }
      secondarySummary =
          String.format(
              Locale.ROOT,
              session.label("sxb.ui.ticket.cash_before_submit", "预计预占 %s · 可用 %s · 不足 %s"),
              session.money(cashReservation.get().totalMinorUnits()),
              session.money(spendableCash),
              session.money(shortfall));
    } else if (session.ticketAutoBatch && session.ticketMode != TicketMode.STOP) {
      secondarySummary =
          session.label("sxb.ui.ticket.auto_batch_summary", "整笔目标交给系统逐日执行；每日最多使用真实流动性百分之十，余额跨日保留");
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
      actionText = session.ticketSubmitText(true);
    } else if (insufficientCashForTicket) {
      actionText = session.label("sxb.ui.ticket.insufficient_cash_short", "可用现金不足");
    } else {
      actionText = session.ticketSubmitText(false);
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
                        && !session.isRuntimeViewStale(),
                    true,
                    session.ticketSide == TicketSide.BUY
                        ? TradingFormContentV1.ToneV1.POSITIVE
                        : TradingFormContentV1.ToneV1.NEGATIVE,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_TICKET_PREVIEW)),
                1f)));
    if (session.ticketSide == TicketSide.SELL
        && session.ticketFinancing != TicketFinancing.SHORT_OPEN) {
      String sellAllOption =
          session.ticketMode == TicketMode.MARKET
              ? TradingTerminalSessionController.OPTION_SELL_ALL_MARKET
              : session.ticketMode == TicketMode.LIMIT
                  ? TradingTerminalSessionController.OPTION_SELL_ALL_LIMIT
                  : TradingTerminalSessionController.OPTION_STOP_ALL;
      blocks.add(
          TradingFormContentV1.row(
              28,
              0,
              TradingFormContentV1.buttonCell(
                  new TradingFormContentV1.ActionV1(
                      "ticket-sell-all",
                      session.label("sxb.ui.ticket.sell_all", "Close entire position"),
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
            session.ticketPositionLine(current, instrumentId)));
    blocks.add(tradingSignalBalanceBlock(market));
    List<TradingFormContentV1.BlockV1> groupedBlocks =
        new ArrayList<TradingFormContentV1.BlockV1>();
    groupedBlocks.add(
        TradingFormContentV1.group(
            "ticket-quote", TradingFormContentV1.ToneV1.ACCENT, blocks.subList(0, quoteEnd)));
    groupedBlocks.add(
        TradingFormContentV1.group(
            "ticket-direction",
            session.ticketSide == TicketSide.BUY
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
            session.label("sxb.ui.position.card", "POSITION").toUpperCase(Locale.ROOT)));
    List<OrderV2> activeBatches =
        TradingTerminalSessionController.activeAutoBatchOrders(snapshot, instrumentId);
    if (!activeBatches.isEmpty() && height >= 190f) {
      long requested = 0L;
      long remaining = 0L;
      for (OrderV2 order : activeBatches) {
        requested =
            TradingTerminalSessionController.saturatedAdd(
                requested, order.requestedQuantity().units());
        remaining =
            TradingTerminalSessionController.saturatedAdd(
                remaining, order.remainingQuantity().units());
      }
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              activeBatches.size() > 1
                  ? TradingFormContentV1.ToneV1.NEGATIVE
                  : TradingFormContentV1.ToneV1.ACCENT,
              session.label("sxb.ui.position.auto_batch_progress", "智能委托")
                  + " "
                  + activeBatches.size()
                  + "  "
                  + Math.max(0L, requested - remaining)
                  + "/"
                  + requested
                  + " · "
                  + session.label("sxb.ui.position.auto_batch_remaining", "剩余")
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
              session.label("sxb.ui.position.none", "No open position for this company.")));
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
              ? session.label("sxb.ui.position.long", "LONG")
              : session.label("sxb.ui.position.short", "SHORT");
      Color sideColor = longPosition ? session.directionBuy : session.directionSell;
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              formToneForColor(sideColor),
              side
                  + "  "
                  + session.label("sxb.ui.position.units", "QTY")
                  + " "
                  + units
                  + "   "
                  + session.label("sxb.ui.position.pnl", "PNL")
                  + " "
                  + (pnl == Long.MIN_VALUE ? "-" : session.signedMoney(pnl))));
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
                  session.label("sxb.ui.position.return", "ROE") + " ",
                  TradingFormContentV1.ToneV1.MUTED),
              TradingFormContentV1.span(roiText, roiTone)));
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              session.label("sxb.ui.position.margin", "MARGIN")
                  + " "
                  + (margin == Long.MIN_VALUE ? "-" : session.money(margin))
                  + (cardWidth >= 260
                      ? "   "
                          + session.label("sxb.ui.position.leverage", "LEV")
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
                  + session.label("sxb.ui.position.margin_ratio", "RATIO")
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
          riskSnapshot.flatMap(
              value ->
                  TradingTerminalSessionController.LIQUIDATION_PRICE_ESTIMATOR.estimate(
                      value, instrumentId));
      String liquidationText = "-";
      if (riskSnapshot.isPresent() && riskPosition != null) {
        liquidationText =
            liquidation
                .map(TradingTerminalSessionController::priceText)
                .orElse(
                    riskSnapshot.get().requiresLiquidation()
                        ? session.label("sxb.ui.position.liquidation_triggered", "Triggered")
                        : session.label("sxb.ui.position.liquidation_none", "None"));
      }
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.MUTED,
              session.label("sxb.ui.position.entry", "ENTRY")
                  + " "
                  + average.stripTrailingZeros().toPlainString()
                  + "   "
                  + session.label("sxb.ui.position.mark", "MARK")
                  + " "
                  + TradingTerminalSessionController.priceText(market.snapshot().cleanMark())
                  + "   "
                  + session.label("sxb.ui.position.liquidation", "LIQ")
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
            session.positionClosePercentageText(),
            UiTextAlignment.LEFT));
    blocks.add(
        TradingFormContentV1.text(
            "position-close-quantity",
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.MUTED,
            session.positionCloseQuantityText(),
            UiTextAlignment.LEFT));
    blocks.add(
        TradingFormContentV1.row(
            26,
            0,
            TradingFormContentV1.sliderCell(
                new TradingFormContentV1.SliderSpecV1(
                    "position-close-slider",
                    TradingTerminalSessionController.POSITION_CLOSE_MIN_PERCENT,
                    TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT,
                    1,
                    session.positionClosePercentageDraft,
                    TradingSliderV1.evenMarkers(
                        TradingTerminalSessionController.POSITION_CLOSE_MIN_PERCENT,
                        TradingTerminalSessionController.POSITION_CLOSE_MAX_PERCENT,
                        4),
                    TradingFormContentV1.ToneV1.INFO,
                    hasPosition,
                    (value, committed) -> {
                      session.positionClosePercentageDraft = value;
                      updatePositionCloseCardLabels();
                      if (committed) {
                        session.preparePositionCloseDraft(value);
                      }
                    }),
                1f,
                80)));
    String leftActionOption =
        activeBatches.isEmpty()
            ? TradingTerminalSessionController.OPTION_POSITION_EXIT_PLAN
            : TradingTerminalSessionController.OPTION_TICKET_CANCEL_AUTO_BATCH;
    blocks.add(
        TradingFormContentV1.row(
            28,
            4,
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "position-card-left-action",
                    activeBatches.isEmpty()
                        ? session.label("sxb.ui.position.exit_plan", "止盈/止损")
                        : session.label("sxb.ui.position.cancel_auto_batch", "撤销智能单"),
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
                    session.label("sxb.ui.position.close", "CLOSE"),
                    hasPosition,
                    false,
                    TradingFormContentV1.ToneV1.ACCENT,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_POSITION_CLOSE)),
                1f,
                72)));
    return new TradingFormContentV1(blocks);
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
              session.label("sxb.ui.position.exit_prices_empty", "止盈 -- / 止损 --")));
      return;
    }
    if (takeProfit.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              formToneForColor(directionColor(takeProfit.get().raw() - entryRaw)),
              exitPlanPriceSummary(
                  session.label("sxb.ui.exit_plan.mode.take_profit", "固定止盈"),
                  takeProfit.get(),
                  entryRaw)));
    }
    if (stopLoss.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              formToneForColor(directionColor(stopLoss.get().raw() - entryRaw)),
              exitPlanPriceSummary(
                  session.label("sxb.ui.exit_plan.mode.stop_loss", "固定止损"),
                  stopLoss.get(),
                  entryRaw)));
    }
    if (trailing.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              formToneForColor(directionColor(trailing.get().raw() - entryRaw)),
              exitPlanPriceSummary(
                  session.label("sxb.ui.exit_plan.mode.trailing", "移动止损"),
                  trailing.get(),
                  entryRaw)));
    }
  }

  private TradingFormContentV1.ToneV1 formToneForColor(Color color) {
    if (session.directionBuy.equals(color)) {
      return TradingFormContentV1.ToneV1.POSITIVE;
    }
    if (session.directionSell.equals(color)) {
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
    java.math.BigDecimal leverage = session.selectedEffectiveLeverage();
    java.math.BigDecimal marginReturnPercent =
        java.math.BigDecimal.valueOf(trigger.raw() - entryRaw)
            .divide(java.math.BigDecimal.valueOf(Math.max(1L, entryRaw)), 8, RoundingMode.HALF_UP)
            .multiply(leverage)
            .movePointRight(2);
    return mode
        + " "
        + TradingTerminalSessionController.priceText(trigger)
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
            session.label("sxb.ui.nav.account", "ACCOUNT").toUpperCase(Locale.ROOT)));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.VALUE,
            TradingFormContentV1.ToneV1.ACCENT,
            session.money(current.account().cash().minorUnits())));
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.CAPTION,
            TradingFormContentV1.ToneV1.TEXT,
            session.label("sxb.ui.runtime.cash_balance", "Cash balance")
                + " "
                + session.money(current.account().cashFree().minorUnits())
                + "   "
                + session.label("sxb.ui.runtime.reserved", "Reserved")
                + " "
                + session.money(current.account().orderReserved().minorUnits())
                + "\n"
                + session.label("sxb.ui.runtime.available_to_withdraw", "Available to withdraw")
                + " "
                + session.money(current.availableToWithdrawMinorUnits())));
    blocks.add(TradingFormContentV1.divider());
    blocks.add(
        TradingFormContentV1.text(
            TradingFormContentV1.TextRoleV1.SECTION,
            TradingFormContentV1.ToneV1.MUTED,
            session
                .label("sxb.ui.ticket.cash_transfer", "CASH TRANSFER")
                .toUpperCase(Locale.ROOT)));
    WalletRecoverySnapshotV1 recoverySnapshot = session.walletRecoverySnapshot();
    boolean normalWalletOperations = recoverySnapshot.normalWalletOperationsAllowed();
    String depositBeforeEdit = session.walletDepositDraft;
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                session.label("sxb.ui.wallet.custom_deposit", "Custom deposit"),
                0.85f,
                70,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "wallet-deposit-input",
                    session.walletDepositDraft,
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    normalWalletOperations,
                    new TradingFormContentV1.TextInputListenerV1() {

                      @Override
                      public void changed(String value) {
                        session.walletDepositDraft = value == null ? "" : value;
                      }

                      @Override
                      public void submitted(String value) {
                        session.walletDepositDraft = value == null ? "" : value.trim();
                      }

                      @Override
                      public void cancelled() {
                        session.walletDepositDraft = depositBeforeEdit;
                        renderLocal();
                      }
                    },
                    StarsectorUiClipboardV1.INSTANCE),
                2.1f,
                72),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-deposit-submit",
                    session.label("sxb.ui.wallet.mode.deposit", "Deposit"),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_INLINE_DEPOSIT)),
                1f,
                56)));
    String withdrawBeforeEdit = session.walletWithdrawalDraft;
    blocks.add(
        TradingFormContentV1.row(
            30,
            4,
            TradingFormContentV1.textCell(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                session.label("sxb.ui.wallet.custom_withdraw", "Custom withdrawal"),
                0.85f,
                70,
                UiTextAlignment.LEFT),
            TradingFormContentV1.textFieldCell(
                new TradingFormContentV1.TextInputSpecV1(
                    "wallet-withdraw-input",
                    session.walletWithdrawalDraft,
                    "0",
                    TextInputStateV1.ModeV1.POSITIVE_INTEGER,
                    normalWalletOperations,
                    new TradingFormContentV1.TextInputListenerV1() {

                      @Override
                      public void changed(String value) {
                        session.walletWithdrawalDraft = value == null ? "" : value;
                      }

                      @Override
                      public void submitted(String value) {
                        session.walletWithdrawalDraft = value == null ? "" : value.trim();
                      }

                      @Override
                      public void cancelled() {
                        session.walletWithdrawalDraft = withdrawBeforeEdit;
                        renderLocal();
                      }
                    },
                    StarsectorUiClipboardV1.INSTANCE),
                2.1f,
                72),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-withdraw-submit",
                    session.label("sxb.ui.wallet.mode.withdraw", "Withdraw"),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.INFO,
                    () -> buttonPressed(TradingTerminalSessionController.OPTION_INLINE_WITHDRAW)),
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
                        session.label("sxb.ui.wallet.deposit_1000", "Deposit %s"),
                        session.money(
                            Money.ofCredits(session.tradingSettings.walletDepositCredits())
                                .minorUnits())),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.POSITIVE,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_DEPOSIT_ONE_THOUSAND)),
                1f,
                72),
            TradingFormContentV1.buttonCell(
                new TradingFormContentV1.ActionV1(
                    "wallet-withdraw-preset",
                    String.format(
                        Locale.ROOT,
                        session.label("sxb.ui.wallet.withdraw_1000", "Withdraw %s"),
                        session.money(
                            Money.ofCredits(session.tradingSettings.walletWithdrawalCredits())
                                .minorUnits())),
                    normalWalletOperations,
                    false,
                    TradingFormContentV1.ToneV1.TEXT,
                    () ->
                        buttonPressed(
                            TradingTerminalSessionController.OPTION_WITHDRAW_ONE_THOUSAND)),
                1f,
                72)));
    blocks.add(TradingFormContentV1.divider());
    if (!recoverySnapshot.available()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.WARNING,
              session.label("sxb.ui.wallet.recovery_section", "WALLET RECOVERY")
                  + ": "
                  + session.label("sxb.ui.wallet.recovery_unavailable", "evidence unavailable")
                  + "\n"
                  + session.label(
                      "sxb.ui.wallet.recovery_reload_hint",
                      "Save and fully reload the campaign before trying again.")));
    } else if (recoverySnapshot.statuses().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.INFO,
              session.label("sxb.ui.runtime.position_value", "Position value")
                  + " "
                  + session.money(current.positionValueMinorUnits())
                  + "   "
                  + session.label("sxb.ui.runtime.active_orders", "Active orders")
                  + " "
                  + current.activeOrders().size()));
    } else {
      WalletRecoveryStatusV1 recovery = recoverySnapshot.statuses().get(0);
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.CAPTION,
              TradingFormContentV1.ToneV1.WARNING,
              session.label("sxb.ui.wallet.recovery_section", "WALLET RECOVERY")
                  + ": "
                  + session.walletModeText(recovery.mode())
                  + " "
                  + session.money(recovery.requestedAmount().minorUnits())
                  + "\n"
                  + (recovery.kind() == WalletShortTransactionStatusKindV1.HOST_EFFECT_PENDING
                      ? session.label("sxb.ui.wallet.state.prepared", "Wallet effect pending")
                      : session.label("sxb.ui.wallet.state.recovery_required", "Recovery required"))
                  + (recovery.compensationApplied()
                      ? " / "
                          + session.label(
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
            || textColor.equals(session.directionBuy)
            || textColor.equals(session.directionSell));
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

  private void setTicketMarginLeverageFromSlider(int halfUnits, boolean commit) {
    MarginLeverageV1 next =
        MarginLeverageV1.clampToMaximum(
            halfUnits, session.tradingSettings.maximumMarginLeverageHalfUnits());
    MarginLeverageV1 effectiveLeverage = session.effectiveTicketMarginLeverage();
    if (next.equals(effectiveLeverage)) {
      session.ticketMarginLeverage = effectiveLeverage;
      if (commit) {
        renderLocal();
      }
      return;
    }
    session.ticketMarginLeverage = next;
    if (activeTradingTicketView != null
        && activeTradingTicketView.form().hasAction("ticket-financing")) {
      activeTradingTicketView
          .form()
          .action("ticket-financing")
          .setLabel(
              session.label("sxb.ui.ticket.financing.margin", "MARGIN")
                  + " "
                  + TradingTerminalSessionController.marginLeverageText(next));
    }
    if (commit) {
      renderLocal();
    }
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
    Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(snapshot);
    if (!selected.isPresent()) {
      setStableQuoteText(ui, state.title, "-", width);
      setStableQuoteText(
          ui, state.quote, session.label("sxb.ui.order.no_market", "No committed market."), width);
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
    setStableQuoteText(ui, state.name, session.instrumentBusinessTitle(instrumentId), width);
    setStableQuoteText(
        ui,
        state.change,
        session.label("sxb.ui.runtime.change", "CHANGE") + "  " + changeText,
        width);
    setStableQuoteText(
        ui,
        state.quote,
        session.label("sxb.ui.runtime.bid", "BID")
            + " "
            + TradingTerminalSessionController.priceText(market.snapshot().bid())
            + "  "
            + session.label("sxb.ui.runtime.ask", "ASK")
            + " "
            + TradingTerminalSessionController.priceText(market.snapshot().ask())
            + "  "
            + session.label("sxb.ui.runtime.spread", "SPREAD")
            + " "
            + TradingTerminalSessionController.rawPriceText(
                Math.subtractExact(market.snapshot().ask().raw(), market.snapshot().bid().raw()))
            + "  "
            + session.label("sxb.ui.orders.fill_tick", "TICK")
            + " "
            + market.snapshot().tick()
            + "  "
            + session.instrumentStatusWithReason(market),
        width);
    String range = "-";
    long high = Long.MIN_VALUE;
    long low = Long.MAX_VALUE;
    for (CommittedPriceSampleV1 sample : session.readPriceHistoryDirect(instrumentId)) {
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
        session.label("sxb.ui.workstation.session_range", "SESSION RANGE")
            + " "
            + range
            + "  "
            + session.label("sxb.ui.runtime.cash_balance", "Cash balance")
            + " "
            + session.money(snapshot.account().cashFree().minorUnits()),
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
          session.label("sxb.ui.runtime.positions", "POSITION")
              + " "
              + units
              + "  "
              + session.label("sxb.ui.workstation.average_cost", "AVG COST")
              + " "
              + average.stripTrailingZeros().toPlainString(),
          width);
    } else {
      setStableQuoteText(
          ui, state.position, session.label("sxb.ui.runtime.positions", "POSITION") + " 0", width);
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
          session.label("sxb.ui.runtime.risk", "RISK")
              + " "
              + session.riskStatusText(riskSnapshot.status())
              + "  "
              + session.label("sxb.ui.runtime.margin_ratio", "MARGIN")
              + " "
              + ratio;
    }
    setStableQuoteText(ui, state.risk, riskText, width);
    String compactTitle =
        TradingTerminalSessionController.priceText(market.snapshot().cleanMark())
            + "   "
            + session.instrumentBusinessTitle(instrumentId)
            + "   "
            + changeText;
    StringBuilder compactDetail =
        new StringBuilder(session.label("sxb.ui.runtime.bid", "BID"))
            .append(' ')
            .append(TradingTerminalSessionController.priceText(market.snapshot().bid()))
            .append("   ")
            .append(session.label("sxb.ui.runtime.ask", "ASK"))
            .append(' ')
            .append(TradingTerminalSessionController.priceText(market.snapshot().ask()));
    if (!"-".equals(range)) {
      compactDetail
          .append("   ")
          .append(session.label("sxb.ui.workstation.session_range", "SESSION RANGE"))
          .append(' ')
          .append(range);
    }
    compactDetail
        .append("   ")
        .append(session.label("sxb.ui.runtime.positions", "POSITION"))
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

  private static Color riskStateColor(CommittedSnapshotV1 snapshot) {
    if (!snapshot.riskResult().isPresent() || !snapshot.riskResult().get().snapshot().isPresent()) {
      return WORKSTATION_ACCENT;
    }
    return riskColor(snapshot.riskResult().get().snapshot().get().status());
  }

  /** 把 NPC 分红公告、权益与两阶段支付动作映射为共享面板块和稳定动作。 */
  private void appendDividendSideBlocks(List<TradingFormContentV1.BlockV1> blocks) {
    if (!session.dividendUiProvider.isPresent()) {
      return;
    }
    if (!session.dividendProjection.isPresent()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              TradingFormContentV1.ToneV1.MUTED,
              session.dividendReadError == null
                  ? session.productLabel(
                      "sxb.ui.dividend.empty.no_runtime",
                      "No dividend runtime is active.",
                      "当前没有运行中的分红系统。")
                  : session.dividendReadError));
      return;
    }
    DividendUiPresenterV1.ProjectionV1 projection = session.dividendProjection.get();
    if (projection.state() != DividendUiPresenterV1.StateV1.READY) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              projection.state() == DividendUiPresenterV1.StateV1.NO_QUOTES
                  ? TradingFormContentV1.ToneV1.WARNING
                  : TradingFormContentV1.ToneV1.MUTED,
              session.dividendStateText(projection.state())));
    }
    if (session.dividendActionMessage != null) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.BODY,
              session.dividendActionMessageError
                  ? TradingFormContentV1.ToneV1.NEGATIVE
                  : TradingFormContentV1.ToneV1.POSITIVE,
              session.dividendActionMessage));
    }
    if (!projection.actions().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.INFO,
              session.productLabel("sxb.ui.dividend.announcements", "ANNOUNCEMENTS", "分红公告")));
      List<DividendUiProvider.DividendActionUiV1> actions =
          TradingTerminalSessionController.limited(projection.actions(), 4);
      for (DividendUiProvider.DividendActionUiV1 action : actions) {
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                action.quoteAvailable()
                    ? TradingFormContentV1.ToneV1.TEXT
                    : TradingFormContentV1.ToneV1.WARNING,
                session.instrumentDisplayName(action.instrumentId())
                    + "  "
                    + session.dividendActionStatusText(action.status())
                    + "  "
                    + session.productLabel("sxb.ui.dividend.announce_day", "ANNOUNCE", "公告日")
                    + " "
                    + StarsectorCampaignTime.gameDate(action.announceDay())
                    + "  "
                    + session.productLabel("sxb.ui.dividend.record_day", "RECORD", "记录日")
                    + " "
                    + StarsectorCampaignTime.gameDate(action.recordDay())
                    + "  "
                    + session.productLabel("sxb.ui.dividend.pay_day", "PAY", "支付日")
                    + " "
                    + StarsectorCampaignTime.gameDate(action.payDay())
                    + "  "
                    + session.productLabel("sxb.ui.dividend.per_share", "PER SHARE", "每股")
                    + " "
                    + session.money(action.amountPerShareMinorUnits())));
      }
      if (projection.actions().size() > actions.size()) {
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                session.label("sxb.ui.risk.more", "More")
                    + ": "
                    + (projection.actions().size() - actions.size())));
      }
    }
    if (!projection.claims().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.INFO,
              session.productLabel("sxb.ui.dividend.claims", "CLAIMS", "权益记录")));
      List<DividendUiProvider.DividendClaimUiV1> claims =
          TradingTerminalSessionController.limited(projection.claims(), 4);
      for (DividendUiProvider.DividendClaimUiV1 claim : claims) {
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                claim.direction() == DividendUiProvider.DividendDirectionUiV1.RECEIVABLE
                    ? TradingFormContentV1.ToneV1.POSITIVE
                    : TradingFormContentV1.ToneV1.NEGATIVE,
                session.instrumentDisplayName(claim.instrumentId())
                    + "  "
                    + session.dividendDirectionText(claim.direction())
                    + "  "
                    + session.productLabel("sxb.ui.orders.quantity", "QTY", "数量")
                    + " "
                    + claim.quantityUnits()
                    + "  "
                    + session.money(claim.amountMinorUnits())
                    + "  "
                    + session.productLabel("sxb.ui.dividend.record_day", "RECORD", "记录日")
                    + " "
                    + StarsectorCampaignTime.gameDate(claim.recordDay())));
      }
      if (projection.claims().size() > claims.size()) {
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.CAPTION,
                TradingFormContentV1.ToneV1.MUTED,
                session.label("sxb.ui.risk.more", "More")
                    + ": "
                    + (projection.claims().size() - claims.size())));
      }
    }
    if (!projection.paymentItems().isEmpty()) {
      blocks.add(
          TradingFormContentV1.text(
              TradingFormContentV1.TextRoleV1.SECTION,
              TradingFormContentV1.ToneV1.INFO,
              session.productLabel("sxb.ui.dividend.payments", "CURRENT PAYMENTS", "当前支付")));
      List<DividendUiPresenterV1.PaymentViewV1> payments =
          TradingTerminalSessionController.limited(projection.paymentItems(), 4);
      for (DividendUiPresenterV1.PaymentViewV1 payment : payments) {
        DividendUiProvider.DividendPaymentItemUiV1 item = payment.item();
        blocks.add(
            TradingFormContentV1.text(
                TradingFormContentV1.TextRoleV1.BODY,
                payment.canPay()
                    ? TradingFormContentV1.ToneV1.TEXT
                    : TradingFormContentV1.ToneV1.MUTED,
                session.instrumentDisplayName(item.instrumentId())
                    + "  "
                    + session.dividendDirectionText(item.direction())
                    + "  "
                    + session.label("sxb.ui.column.remaining", "REMAINING")
                    + " "
                    + session.money(item.remainingAmountMinorUnits())
                    + "  "
                    + session.dividendReasonText(payment.reasonCode())));
        if (item.claimId().equals(session.pendingDividendClaimId)) {
          blocks.add(
              TradingFormContentV1.text(
                  TradingFormContentV1.TextRoleV1.CAPTION,
                  TradingFormContentV1.ToneV1.WARNING,
                  session.productLabel(
                      "sxb.ui.dividend.review.payment",
                      "Confirm this dividend payment? The ledger is authoritative.",
                      "确认执行本次分红支付？最终结果以账本为准。")));
          blocks.add(
              TradingFormContentV1.row(
                  30,
                  4,
                  TradingFormContentV1.buttonCell(
                      new TradingFormContentV1.ActionV1(
                          TradingTerminalSessionController.OPTION_DIVIDEND_CONFIRM,
                          session.label("sxb.ui.command.submit", "CONFIRM"),
                          true,
                          false,
                          TradingFormContentV1.ToneV1.ACCENT,
                          () ->
                              buttonPressed(
                                  TradingTerminalSessionController.OPTION_DIVIDEND_CONFIRM)),
                      0.56f,
                      96),
                  TradingFormContentV1.buttonCell(
                      new TradingFormContentV1.ActionV1(
                          TradingTerminalSessionController.OPTION_DIVIDEND_CANCEL,
                          session.label("sxb.ui.command.cancel", "CANCEL"),
                          true,
                          false,
                          TradingFormContentV1.ToneV1.MUTED,
                          () ->
                              buttonPressed(
                                  TradingTerminalSessionController.OPTION_DIVIDEND_CANCEL)),
                      0.44f,
                      80)));
        } else if (payment.canPay()) {
          String optionId =
              TradingTerminalSessionController.OPTION_DIVIDEND_PAY_PREFIX + item.claimId();
          blocks.add(
              TradingFormContentV1.row(
                  30,
                  4,
                  TradingFormContentV1.buttonCell(
                      new TradingFormContentV1.ActionV1(
                          optionId,
                          session.productLabel("sxb.ui.dividend.action.pay", "PAY", "支付")
                              + " "
                              + TradingTerminalSessionController.compactInstrumentName(
                                  session.instrumentDisplayName(item.instrumentId()), 18)
                              + " "
                              + session.money(item.remainingAmountMinorUnits()),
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
                session.label("sxb.ui.risk.more", "More")
                    + ": "
                    + (projection.paymentItems().size() - payments.size())));
      }
    }
  }

  /** 文本回退只展示摘要，不暴露 claim/hash，也不在文本路径合成支付按钮。 */
  private void renderDividendText(TextPanelAPI text) {
    if (!session.dividendUiProvider.isPresent()) {
      return;
    }
    text.addPara(session.productLabel("sxb.ui.dividend.title", "Dividends", "分红"), Color.CYAN);
    if (!session.dividendProjection.isPresent()) {
      text.addPara(
          session.dividendReadError == null
              ? session.productLabel(
                  "sxb.ui.dividend.empty.no_runtime",
                  "No dividend runtime is active.",
                  "当前没有运行中的分红系统。")
              : session.dividendReadError,
          Color.GRAY);
      return;
    }
    DividendUiPresenterV1.ProjectionV1 projection = session.dividendProjection.get();
    text.addPara(session.dividendStateText(projection.state()), Color.LIGHT_GRAY);
    for (DividendUiProvider.DividendActionUiV1 action :
        TradingTerminalSessionController.limited(projection.actions(), 4)) {
      text.addPara(
          session.instrumentDisplayName(action.instrumentId())
              + "  "
              + session.dividendActionStatusText(action.status())
              + "  "
              + session.productLabel("sxb.ui.dividend.pay_day", "PAY", "支付日")
              + " "
              + action.payDay()
              + "  "
              + session.productLabel("sxb.ui.dividend.per_share", "PER SHARE", "每股")
              + " "
              + session.money(action.amountPerShareMinorUnits()),
          Color.LIGHT_GRAY);
    }
    for (DividendUiPresenterV1.PaymentViewV1 payment :
        TradingTerminalSessionController.limited(projection.paymentItems(), 4)) {
      text.addPara(
          session.instrumentDisplayName(payment.item().instrumentId())
              + "  "
              + session.dividendDirectionText(payment.item().direction())
              + "  "
              + session.money(payment.item().remainingAmountMinorUnits())
              + "  "
              + session.dividendReasonText(payment.reasonCode()),
          payment.canPay() ? Color.GREEN : Color.GRAY);
    }
  }

  /** 诊断主区使用共享只读滚动态，不再按 Tooltip 高度截断技术详情和事件时间线。 */
  private ReadOnlyDataContentV1 diagnosticsMainContent(CommittedSnapshotV1 snapshot) {
    PersistenceStatusSummaryV1 status = session.safePersistenceStatus();
    List<ReadOnlyDataContentV1.BlockV1> blocks = new ArrayList<ReadOnlyDataContentV1.BlockV1>();
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session.label("sxb.ui.diagnostic.runtime", "RUNTIME").toUpperCase(Locale.ROOT)));
    String clock = session.label("sxb.ui.diagnostic.not_available", "N/A");
    Optional<FillStagedCommitMarketStateV1> firstMarket =
        snapshot.markets().values().stream().findFirst();
    if (firstMarket.isPresent()) {
      clock =
          session.label("sxb.ui.chart.day", "DAY")
              + " "
              + firstMarket.get().snapshot().dayId()
              + "  "
              + session.label("sxb.ui.chart.axis", "TICK")
              + " "
              + firstMarket.get().snapshot().tick();
    }
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            session.label("sxb.ui.runtime.generation", "Generation")
                + " "
                + TradingTerminalSessionController.shortId(
                    snapshot.observation().generationId().value())
                + "   "
                + clock
                + "   "
                + session.label("sxb.ui.status.data", "DATA")
                + " "
                + session.workstationDataStateText()));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session.label("sxb.ui.diagnostic.field.last_runtime_error", "Last read error")
                + " "
                + (session.lastRuntimeFailureCode == null
                        || session.lastRuntimeFailureCode.trim().isEmpty()
                    ? session.label("sxb.ui.diagnostic.overall.ok", "OK")
                    : session.lastRuntimeFailureCode)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session
                .label("sxb.ui.diagnostic.persistence", "PERSISTENCE")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            status.writeAllowed()
                ? ReadOnlyDataContentV1.ToneV1.TEXT
                : ReadOnlyDataContentV1.ToneV1.WARNING,
            session.label("sxb.ui.diagnostic.state", "STATUS")
                + " "
                + status.statusCode()
                + "   "
                + session.label("sxb.ui.diagnostic.field.write_allowed", "WRITE")
                + " "
                + (status.writeAllowed()
                    ? session.label("sxb.ui.status.writable", "Writable")
                    : session.label("sxb.ui.status.read_only", "Read-only"))
                + "   "
                + session.label("sxb.ui.diagnostic.field.map_identity", "MAP")
                + " "
                + (status.mapIdentityStable()
                    ? session.label("sxb.ui.diagnostic.map_stable", "Map stable")
                    : session.label("sxb.ui.diagnostic.map_changed", "Map changed"))));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session
                .label("sxb.ui.diagnostic.market_health", "MARKET HEALTH")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            ReadOnlyDataContentV1.ToneV1.INFO,
            session.diagnosticMarketStatusSummary(snapshot)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.CAPTION,
            ReadOnlyDataContentV1.ToneV1.TEXT,
            session.label("sxb.ui.runtime.positions", "POSITION LOTS")
                + " "
                + snapshot.positionLots().size()
                + "   "
                + session.label("sxb.ui.orders.section", "ACTIVE ORDERS")
                + " "
                + snapshot.activeOrders().size()));
    appendDiagnosticsRiskTimelineBlocks(blocks, snapshot);
    if (session.displaySettings.showParticipantAttribution()) {
      Optional<FillStagedCommitMarketStateV1> selected = session.selectedMarket(snapshot);
      if (selected.isPresent()) {
        new ParticipantAttributionPanelV1(session.localization, session.snapshot)
            .appendDiagnosticsBlocks(blocks, selected.get());
      }
    }
    if (session.testTools.enabled()) {
      session
          .testTools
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
    RiskEventTimelineViewV1 timeline = session.riskTimeline(snapshot);
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.SECTION,
            ReadOnlyDataContentV1.ToneV1.MUTED,
            session
                .productLabel("sxb.ui.risk.timeline.title", "RISK & ORDER EVENTS", "风险与订单事件")
                .toUpperCase(Locale.ROOT)));
    blocks.add(
        readOnlyText(
            ReadOnlyDataContentV1.TextRoleV1.BODY,
            readOnlyRiskTone(snapshot),
            session.productLabel("sxb.ui.risk.timeline.current", "CURRENT RISK", "当前风险")
                + "  "
                + session.currentRiskStateCode(snapshot)));
    if (timeline.isEmpty()) {
      blocks.add(
          readOnlyText(
              ReadOnlyDataContentV1.TextRoleV1.BODY,
              ReadOnlyDataContentV1.ToneV1.MUTED,
              session.productLabel(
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
              session.riskEventLine(event)));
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
    String value = session.label(action.labelKey(), action.fallbackLabel());
    Object[] args = action.formatArgs();
    return args.length == 0 ? value : String.format(Locale.ROOT, value, args);
  }

  private void drawWorkstationChart(float alphaMult) {
    if (!session.isCommodityWorkspaceActive()
        || !session.workstationChartVisible
        || workstationPosition == null
        || (!session.displaySnapshot().isPresent() && !session.isCommodityWorkspaceActive())
        || session.workstationChartInstrumentId == null) {
      workstationChartDrawCache.clear();
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = session.currentChartCandles();
    if (allCandles.isEmpty()) {
      workstationChartDrawCache.clear();
      return;
    }
    session.ensureChartViewport(session.workstationChartInstrumentId, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session.visibleChartCandles(allCandles);
    if (visibleCandles.isEmpty()) {
      workstationChartDrawCache.clear();
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 selectedQuote = session.selectedCommodityQuoteOrNull();
    long chartTick = selectedQuote == null ? -1L : selectedQuote.tick();
    if (allCandles.size() != lastLoggedChartPointCount
        || chartTick != lastLoggedChartTick
        || !session.workstationChartInstrumentId.equals(lastLoggedChartInstrumentId)) {
      lastLoggedChartPointCount = allCandles.size();
      lastLoggedChartTick = chartTick;
      lastLoggedChartInstrumentId = session.workstationChartInstrumentId;
      session.logUiDetailed(
          "chart instrument="
              + session.instrumentSectorCode(session.workstationChartInstrumentId)
              + " tick="
              + chartTick
              + " points="
              + allCandles.size()
              + " mode="
              + session.chartMode);
    }
    ChartFrameGeometryV1 geometry =
        workstationChartDrawCache.frameGeometry(
            workstationPosition.getX(),
            workstationPosition.getY(),
            workstationPosition.getWidth(),
            workstationPosition.getHeight(),
            workstationChartX,
            workstationChartY,
            session.workstationChartWidth,
            workstationChartHeight,
            !session.isCommodityWorkspaceActive()
                && session.chartIndicator != PriceChartIndicatorV1.NONE,
            !session.isCommodityWorkspaceActive() && session.chartVolumeVisible);
    if (geometry == null) {
      return;
    }
    lastChartDrawX = geometry.absoluteX;
    lastChartDrawBottom = geometry.chartPlotBottom;
    lastChartDrawWidth = geometry.chartWidth;
    lastChartDrawHeight = geometry.chartTop - geometry.chartPlotBottom;
    PriceChartRenderSeriesV1 renderSeries = session.chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 priceRange = session.chartPriceRange(renderSeries);
    WorkstationChartPlanV1 plan =
        workstationChartDrawCache.plan(
            allCandles,
            visibleCandles,
            session.chartViewport,
            renderSeries,
            session.chartPriceViewport,
            priceRange,
            session.workstationChartInstrumentId,
            session.chartMode,
            session.chartIndicator,
            geometry,
            session.directionUp.getRGB(),
            session.directionDown.getRGB());
    if (plan == null) {
      return;
    }
    GL11.glPushAttrib(
        GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT | GL11.GL_SCISSOR_BIT);
    GL11.glEnable(GL11.GL_SCISSOR_TEST);
    GL11.glScissor(
        geometry.scissorX, geometry.scissorY, geometry.scissorWidth, geometry.scissorHeight);
    plan.paint(GL_WORKSTATION_CHART_PAINT_TARGET, alphaMult);
    if (!session.isCommodityWorkspaceActive() && session.displaySnapshot().isPresent()) {
      drawChartEventMarkers(
          session.displaySnapshot().get(),
          session.workstationChartInstrumentId,
          session.chartViewport.startIndex(),
          session.chartViewport.endExclusive(),
          visibleCandles,
          geometry.absoluteX,
          geometry.chartPlotBottom,
          geometry.chartTop,
          geometry.chartWidth,
          plan.rangeMinimum,
          plan.rangeSpan,
          alphaMult);
      drawChartOverlays(
          session.displaySnapshot().get(),
          session.workstationChartInstrumentId,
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
            plan, session.chartCrosshairVisible, session.chartCrosshairX, session.chartCrosshairY);
    if (cursor != null) {
      cursor.paint(GL_WORKSTATION_CHART_PAINT_TARGET, alphaMult);
    }
    if (geometry.indicatorHeight > 0f) {
      drawTechnicalIndicator(
          renderSeries,
          session.chartIndicator,
          geometry.absoluteX,
          geometry.chartBottom,
          geometry.chartWidth,
          geometry.indicatorHeight,
          session.chartViewport.startIndex(),
          session.chartViewport.visiblePointCount(),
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

  private static void drawCandleChart(
      WorkstationChartPlanV1 plan, WorkstationChartPaintTargetV1 target, float alphaMult) {
    target.drawChartCandles(plan, alphaMult);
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
      WorkstationChartPlanV1 plan, WorkstationChartPaintTargetV1 target, float alphaMult) {
    target.drawChartMovingAverage(plan.movingAverage5, alphaMult);
    target.drawChartMovingAverage(plan.movingAverage10, alphaMult);
    target.drawChartMovingAverage(plan.movingAverage20, alphaMult);
  }

  /** 当前图表可见窗口与显示几何的不可变快照；缓存只替换当前一份，不按帧累积。 */
  static final class WorkstationChartPlanV1 {
    final List<PriceChartProjectedSeriesV1.CandleV1> allCandles;
    final List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles;
    final PriceChartViewportV1 viewport;
    final PriceChartRenderSeriesV1 renderSeries;
    final PriceChartPriceViewportV1 priceViewport;
    final String instrumentId;
    final ChartMode chartMode;
    final PriceChartIndicatorV1 chartIndicator;
    final ChartFrameGeometryV1 geometry;
    final int directionUpRgb;
    final int directionDownRgb;
    final int directionNeutralRgb;
    final int gridRgb;
    final int accentRgb;
    final long rangeMinimum;
    final long rangeSpan;
    final float[] gridHorizontalVertices;
    final float[] gridVerticalVertices;
    final WorkstationCandleGeometryV1 positiveCandles;
    final WorkstationCandleGeometryV1 negativeCandles;
    final WorkstationCandleGeometryV1 neutralCandles;
    final float[] priceLineVertices;
    final float singleLineY;
    final boolean flatPriceSpan;
    final WorkstationMovingAverageGeometryV1 movingAverage5;
    final WorkstationMovingAverageGeometryV1 movingAverage10;
    final WorkstationMovingAverageGeometryV1 movingAverage20;

    private WorkstationChartPlanV1(
        List<PriceChartProjectedSeriesV1.CandleV1> allCandles,
        List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles,
        PriceChartViewportV1 viewport,
        PriceChartRenderSeriesV1 renderSeries,
        PriceChartPriceViewportV1 priceViewport,
        String instrumentId,
        ChartMode chartMode,
        PriceChartIndicatorV1 chartIndicator,
        ChartFrameGeometryV1 geometry,
        int directionUpRgb,
        int directionDownRgb,
        int directionNeutralRgb,
        int gridRgb,
        int accentRgb,
        long rangeMinimum,
        long rangeSpan,
        float[] gridHorizontalVertices,
        float[] gridVerticalVertices,
        WorkstationCandleGeometryV1 positiveCandles,
        WorkstationCandleGeometryV1 negativeCandles,
        WorkstationCandleGeometryV1 neutralCandles,
        float[] priceLineVertices,
        float singleLineY,
        boolean flatPriceSpan,
        WorkstationMovingAverageGeometryV1 movingAverage5,
        WorkstationMovingAverageGeometryV1 movingAverage10,
        WorkstationMovingAverageGeometryV1 movingAverage20) {
      this.allCandles = allCandles;
      this.visibleCandles = visibleCandles;
      this.viewport = viewport;
      this.renderSeries = renderSeries;
      this.priceViewport = priceViewport;
      this.instrumentId = instrumentId;
      this.chartMode = chartMode;
      this.chartIndicator = chartIndicator;
      this.geometry = geometry;
      this.directionUpRgb = directionUpRgb;
      this.directionDownRgb = directionDownRgb;
      this.directionNeutralRgb = directionNeutralRgb;
      this.gridRgb = gridRgb;
      this.accentRgb = accentRgb;
      this.rangeMinimum = rangeMinimum;
      this.rangeSpan = rangeSpan;
      this.gridHorizontalVertices = gridHorizontalVertices;
      this.gridVerticalVertices = gridVerticalVertices;
      this.positiveCandles = positiveCandles;
      this.negativeCandles = negativeCandles;
      this.neutralCandles = neutralCandles;
      this.priceLineVertices = priceLineVertices;
      this.singleLineY = singleLineY;
      this.flatPriceSpan = flatPriceSpan;
      this.movingAverage5 = movingAverage5;
      this.movingAverage10 = movingAverage10;
      this.movingAverage20 = movingAverage20;
    }

    private boolean matches(
        List<PriceChartProjectedSeriesV1.CandleV1> nextAllCandles,
        List<PriceChartProjectedSeriesV1.CandleV1> nextVisibleCandles,
        PriceChartViewportV1 nextViewport,
        PriceChartRenderSeriesV1 nextRenderSeries,
        PriceChartPriceViewportV1 nextPriceViewport,
        PriceChartPriceViewportV1.RangeV1 nextPriceRange,
        String nextInstrumentId,
        ChartMode nextChartMode,
        PriceChartIndicatorV1 nextChartIndicator,
        ChartFrameGeometryV1 nextGeometry,
        int nextDirectionUpRgb,
        int nextDirectionDownRgb) {
      return allCandles == nextAllCandles
          && visibleCandles == nextVisibleCandles
          && viewport == nextViewport
          && renderSeries == nextRenderSeries
          && priceViewport == nextPriceViewport
          && rangeMinimum == nextPriceRange.minimum()
          && rangeSpan == nextPriceRange.span()
          && Objects.equals(instrumentId, nextInstrumentId)
          && chartMode == nextChartMode
          && chartIndicator == nextChartIndicator
          && geometry == nextGeometry
          && directionUpRgb == nextDirectionUpRgb
          && directionDownRgb == nextDirectionDownRgb;
    }

    private static WorkstationChartPlanV1 build(
        List<PriceChartProjectedSeriesV1.CandleV1> allCandles,
        List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles,
        PriceChartViewportV1 viewport,
        PriceChartRenderSeriesV1 renderSeries,
        PriceChartPriceViewportV1 priceViewport,
        PriceChartPriceViewportV1.RangeV1 priceRange,
        String instrumentId,
        ChartMode chartMode,
        PriceChartIndicatorV1 chartIndicator,
        ChartFrameGeometryV1 geometry,
        int directionUpRgb,
        int directionDownRgb) {
      int neutralRgb = Color.LIGHT_GRAY.getRGB();
      int gridRgb = WORKSTATION_GRID.getRGB();
      int accentRgb = WORKSTATION_ACCENT.getRGB();
      long minimum = priceRange.minimum();
      long span = priceRange.span();
      float chartHeight = geometry.chartTop - geometry.chartPlotBottom;
      float[] gridHorizontal = new float[5 * 4];
      int horizontalOffset = 0;
      for (int line = 0; line <= 4; line++) {
        float y = geometry.chartPlotBottom + chartHeight * line / 4f;
        gridHorizontal[horizontalOffset++] = geometry.absoluteX;
        gridHorizontal[horizontalOffset++] = y;
        gridHorizontal[horizontalOffset++] = geometry.absoluteX + geometry.chartWidth;
        gridHorizontal[horizontalOffset++] = y;
      }
      float[] gridVertical = new float[5 * 4];
      int verticalOffset = 0;
      for (int line = 1; line < 6; line++) {
        float x = geometry.absoluteX + geometry.chartWidth * line / 6f;
        gridVertical[verticalOffset++] = x;
        gridVertical[verticalOffset++] = geometry.chartPlotBottom;
        gridVertical[verticalOffset++] = x;
        gridVertical[verticalOffset++] = geometry.chartTop;
      }
      WorkstationCandleGeometryV1 positive = WorkstationCandleGeometryV1.EMPTY;
      WorkstationCandleGeometryV1 negative = WorkstationCandleGeometryV1.EMPTY;
      WorkstationCandleGeometryV1 neutral = WorkstationCandleGeometryV1.EMPTY;
      float[] priceLineVertices = null;
      float singleLineY = 0f;
      if (chartMode == ChartMode.CANDLE) {
        for (int direction : CANDLE_BATCH_DIRECTIONS) {
          WorkstationCandleGeometryV1 batch =
              buildWorkstationCandleGeometry(
                  visibleCandles,
                  direction,
                  geometry.absoluteX,
                  geometry.chartPlotBottom,
                  geometry.chartWidth,
                  chartHeight,
                  minimum,
                  span);
          if (direction > 0) {
            positive = batch;
          } else if (direction < 0) {
            negative = batch;
          } else {
            neutral = batch;
          }
        }
      } else if (visibleCandles.size() == 1) {
        singleLineY = geometry.chartPlotBottom + chartHeight * 0.5f;
      } else {
        priceLineVertices = new float[visibleCandles.size() * 2];
        int offset = 0;
        for (int index = 0; index < visibleCandles.size(); index++) {
          float x =
              PriceChartBarGeometryV1.centerX(
                  geometry.absoluteX, geometry.chartWidth, visibleCandles.size(), index);
          float normalized =
              span == 0L ? 0.5f : (visibleCandles.get(index).close() - minimum) / (float) span;
          priceLineVertices[offset++] = x;
          priceLineVertices[offset++] = geometry.chartPlotBottom + chartHeight * normalized;
        }
      }
      boolean flatPriceSpan = renderSeries.minimumRaw() == renderSeries.maximumRaw();
      WorkstationMovingAverageGeometryV1 movingAverage5 = WorkstationMovingAverageGeometryV1.EMPTY;
      WorkstationMovingAverageGeometryV1 movingAverage10 = WorkstationMovingAverageGeometryV1.EMPTY;
      WorkstationMovingAverageGeometryV1 movingAverage20 = WorkstationMovingAverageGeometryV1.EMPTY;
      if (!flatPriceSpan) {
        int seriesSize = renderSeries.closes().size();
        movingAverage5 =
            buildWorkstationMovingAverageGeometry(
                renderSeries.movingAverage5(),
                seriesSize,
                WORKSTATION_MA5.getRGB(),
                geometry.absoluteX,
                geometry.chartPlotBottom,
                geometry.chartWidth,
                chartHeight,
                minimum,
                span);
        movingAverage10 =
            buildWorkstationMovingAverageGeometry(
                renderSeries.movingAverage10(),
                seriesSize,
                WORKSTATION_MA10.getRGB(),
                geometry.absoluteX,
                geometry.chartPlotBottom,
                geometry.chartWidth,
                chartHeight,
                minimum,
                span);
        movingAverage20 =
            buildWorkstationMovingAverageGeometry(
                renderSeries.movingAverage20(),
                seriesSize,
                WORKSTATION_MA20.getRGB(),
                geometry.absoluteX,
                geometry.chartPlotBottom,
                geometry.chartWidth,
                chartHeight,
                minimum,
                span);
      }
      return new WorkstationChartPlanV1(
          allCandles,
          visibleCandles,
          viewport,
          renderSeries,
          priceViewport,
          instrumentId,
          chartMode,
          chartIndicator,
          geometry,
          directionUpRgb,
          directionDownRgb,
          neutralRgb,
          gridRgb,
          accentRgb,
          minimum,
          span,
          gridHorizontal,
          gridVertical,
          positive,
          negative,
          neutral,
          priceLineVertices,
          singleLineY,
          flatPriceSpan,
          movingAverage5,
          movingAverage10,
          movingAverage20);
    }

    void paint(WorkstationChartPaintTargetV1 target, float alphaMult) {
      target.drawChartGrid(this, alphaMult);
      if (chartMode == ChartMode.CANDLE) {
        // 单样本或横盘也必须交给蜡烛绘制器，至少保留真实开收中点扩展后的实体和影线。
        drawCandleChart(this, target, alphaMult);
      } else if (visibleCandles.size() == 1) {
        // 单个已提交价格点没有横向跨度，绘制水平参考线，避免产生无限 GL 坐标或不可见的零长度线段。
        target.drawChartSinglePriceLine(this, alphaMult);
      } else {
        target.drawChartLineSeries(this, alphaMult);
      }
      if (!flatPriceSpan) {
        drawMovingAverageChart(this, target, alphaMult);
      }
    }
  }

  /** 单个方向的蜡烛影线与实体顶点；按方向聚集后保持逐蜡烛索引顺序。 */
  static final class WorkstationCandleGeometryV1 {
    static final WorkstationCandleGeometryV1 EMPTY =
        new WorkstationCandleGeometryV1(new float[0], new float[0]);

    final float[] wicks;
    final float[] bodies;

    WorkstationCandleGeometryV1(float[] wicks, float[] bodies) {
      this.wicks = wicks;
      this.bodies = bodies;
    }
  }

  /** 一条均线的连续段顶点及每段长度；缺失值仍保持断线。 */
  static final class WorkstationMovingAverageGeometryV1 {
    static final WorkstationMovingAverageGeometryV1 EMPTY =
        new WorkstationMovingAverageGeometryV1(0, new float[0], new int[0]);

    final int rgb;
    final float[] vertices;
    final int[] runLengths;

    WorkstationMovingAverageGeometryV1(int rgb, float[] vertices, int[] runLengths) {
      this.rgb = rgb;
      this.vertices = vertices;
      this.runLengths = runLengths;
    }
  }

  /** 当前刻度区域尺寸、主图/副图分隔和裁剪框；同输入复用同一对象。 */
  static final class ChartFrameGeometryV1 {
    final float absoluteX;
    final float chartBottom;
    final float chartTop;
    final float chartWidth;
    final float chartPlotBottom;
    final float indicatorHeight;
    final float volumeHeight;
    final float volumeBottom;
    final int scissorX;
    final int scissorY;
    final int scissorWidth;
    final int scissorHeight;

    ChartFrameGeometryV1(
        float absoluteX,
        float chartBottom,
        float chartTop,
        float chartWidth,
        float chartPlotBottom,
        float indicatorHeight,
        float volumeHeight,
        float volumeBottom,
        int scissorX,
        int scissorY,
        int scissorWidth,
        int scissorHeight) {
      this.absoluteX = absoluteX;
      this.chartBottom = chartBottom;
      this.chartTop = chartTop;
      this.chartWidth = chartWidth;
      this.chartPlotBottom = chartPlotBottom;
      this.indicatorHeight = indicatorHeight;
      this.volumeHeight = volumeHeight;
      this.volumeBottom = volumeBottom;
      this.scissorX = scissorX;
      this.scissorY = scissorY;
      this.scissorWidth = scissorWidth;
      this.scissorHeight = scissorHeight;
    }
  }

  /** 仅保存当前图表计划、几何和十字光标；命中失败或尺寸非法时清空引用。 */
  static final class WorkstationChartDrawCacheV1 {
    private boolean frameResolved;
    private float panelX;
    private float panelY;
    private float panelWidth;
    private float panelHeight;
    private float chartOffsetX;
    private float chartOffsetY;
    private float chartAllocatedWidth;
    private float chartAllocatedHeight;
    private boolean indicatorRequested;
    private boolean volumeRequested;
    private ChartFrameGeometryV1 frameGeometry;
    private WorkstationChartPlanV1 plan;
    private WorkstationChartCursorPlanV1 cursor;
    private int frameGeometryBuildCount;
    private int planBuildCount;
    private int cursorBuildCount;

    ChartFrameGeometryV1 frameGeometry(
        float nextPanelX,
        float nextPanelY,
        float nextPanelWidth,
        float nextPanelHeight,
        float nextChartOffsetX,
        float nextChartOffsetY,
        float nextChartAllocatedWidth,
        float nextChartAllocatedHeight,
        boolean nextIndicatorRequested,
        boolean nextVolumeRequested) {
      if (frameResolved
          && sameFloat(panelX, nextPanelX)
          && sameFloat(panelY, nextPanelY)
          && sameFloat(panelWidth, nextPanelWidth)
          && sameFloat(panelHeight, nextPanelHeight)
          && sameFloat(chartOffsetX, nextChartOffsetX)
          && sameFloat(chartOffsetY, nextChartOffsetY)
          && sameFloat(chartAllocatedWidth, nextChartAllocatedWidth)
          && sameFloat(chartAllocatedHeight, nextChartAllocatedHeight)
          && indicatorRequested == nextIndicatorRequested
          && volumeRequested == nextVolumeRequested) {
        return frameGeometry;
      }
      PriceChartVerticalBudgetV1 verticalBudget =
          PriceChartVerticalBudgetV1.resolve(
              nextChartAllocatedHeight, nextIndicatorRequested, nextVolumeRequested);
      float panelBottom =
          nextPanelY + nextPanelHeight - nextChartOffsetY - nextChartAllocatedHeight;
      float chartBottom = panelBottom + verticalBudget.bottomInset();
      float chartTop = panelBottom + nextChartAllocatedHeight - verticalBudget.topInset();
      float chartWidth = Math.max(20f, nextChartAllocatedWidth - 112f);
      float indicatorHeight = verticalBudget.indicatorHeight();
      float volumeHeight = verticalBudget.volumeHeight();
      float volumeBottom = chartBottom + (indicatorHeight > 0f ? indicatorHeight + 6f : 0f);
      float chartPlotBottom = volumeBottom + (volumeHeight > 0f ? volumeHeight + 6f : 0f);
      ChartFrameGeometryV1 nextGeometry = null;
      if (chartTop > chartBottom && chartPlotBottom < chartTop) {
        float absoluteX = nextPanelX + nextChartOffsetX + 12f;
        nextGeometry =
            new ChartFrameGeometryV1(
                absoluteX,
                chartBottom,
                chartTop,
                chartWidth,
                chartPlotBottom,
                indicatorHeight,
                volumeHeight,
                volumeBottom,
                Math.max(0, (int) absoluteX),
                Math.max(0, (int) chartBottom),
                Math.max(1, (int) chartWidth),
                Math.max(1, (int) (chartTop - chartBottom)));
      }
      panelX = nextPanelX;
      panelY = nextPanelY;
      panelWidth = nextPanelWidth;
      panelHeight = nextPanelHeight;
      chartOffsetX = nextChartOffsetX;
      chartOffsetY = nextChartOffsetY;
      chartAllocatedWidth = nextChartAllocatedWidth;
      chartAllocatedHeight = nextChartAllocatedHeight;
      indicatorRequested = nextIndicatorRequested;
      volumeRequested = nextVolumeRequested;
      frameResolved = true;
      frameGeometry = nextGeometry;
      frameGeometryBuildCount++;
      plan = null;
      cursor = null;
      return frameGeometry;
    }

    WorkstationChartPlanV1 plan(
        List<PriceChartProjectedSeriesV1.CandleV1> allCandles,
        List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles,
        PriceChartViewportV1 viewport,
        PriceChartRenderSeriesV1 renderSeries,
        PriceChartPriceViewportV1 priceViewport,
        PriceChartPriceViewportV1.RangeV1 priceRange,
        String instrumentId,
        ChartMode chartMode,
        PriceChartIndicatorV1 chartIndicator,
        ChartFrameGeometryV1 geometry,
        int directionUpRgb,
        int directionDownRgb) {
      if (plan != null
          && plan.matches(
              allCandles,
              visibleCandles,
              viewport,
              renderSeries,
              priceViewport,
              priceRange,
              instrumentId,
              chartMode,
              chartIndicator,
              geometry,
              directionUpRgb,
              directionDownRgb)) {
        return plan;
      }
      cursor = null;
      if (geometry == null
          || allCandles == null
          || allCandles.isEmpty()
          || visibleCandles == null
          || visibleCandles.isEmpty()
          || viewport == null
          || renderSeries == null
          || priceViewport == null
          || priceRange == null
          || chartMode == null
          || chartIndicator == null) {
        plan = null;
        return null;
      }
      WorkstationChartPlanV1 nextPlan =
          WorkstationChartPlanV1.build(
              allCandles,
              visibleCandles,
              viewport,
              renderSeries,
              priceViewport,
              priceRange,
              instrumentId,
              chartMode,
              chartIndicator,
              geometry,
              directionUpRgb,
              directionDownRgb);
      plan = nextPlan;
      planBuildCount++;
      return plan;
    }

    WorkstationChartCursorPlanV1 cursor(
        WorkstationChartPlanV1 currentPlan, boolean visible, float x, float y) {
      if (!visible || currentPlan == null) {
        cursor = null;
        return null;
      }
      if (cursor != null && cursor.matches(currentPlan, x, y)) {
        return cursor;
      }
      cursor = new WorkstationChartCursorPlanV1(currentPlan, x, y);
      cursorBuildCount++;
      return cursor;
    }

    void clear() {
      frameResolved = false;
      frameGeometry = null;
      plan = null;
      cursor = null;
    }

    int frameGeometryBuildCountForTests() {
      return frameGeometryBuildCount;
    }

    int planBuildCountForTests() {
      return planBuildCount;
    }

    int cursorBuildCountForTests() {
      return cursorBuildCount;
    }

    int retainedPlanCountForTests() {
      return plan == null ? 0 : 1;
    }

    int retainedCursorCountForTests() {
      return cursor == null ? 0 : 1;
    }

    private static boolean sameFloat(float left, float right) {
      return Float.floatToRawIntBits(left) == Float.floatToRawIntBits(right);
    }
  }

  /** 十字光标只保存所属计划与两个坐标，不使静态蜡烛和均线几何失效。 */
  static final class WorkstationChartCursorPlanV1 {
    final WorkstationChartPlanV1 plan;
    final float x;
    final float y;

    WorkstationChartCursorPlanV1(WorkstationChartPlanV1 plan, float x, float y) {
      this.plan = plan;
      this.x = x;
      this.y = y;
    }

    boolean matches(WorkstationChartPlanV1 nextPlan, float nextX, float nextY) {
      return plan == nextPlan
          && Float.floatToRawIntBits(x) == Float.floatToRawIntBits(nextX)
          && Float.floatToRawIntBits(y) == Float.floatToRawIntBits(nextY);
    }

    void paint(WorkstationChartPaintTargetV1 target, float alphaMult) {
      target.drawChartCrosshair(plan, x, y, alphaMult);
    }
  }

  /** 仅接收已缓存批几何的绘制目标；测试使用同一接口记录离线命令。 */
  interface WorkstationChartPaintTargetV1 {
    void drawChartGrid(WorkstationChartPlanV1 plan, float alphaMult);

    void drawChartCandles(WorkstationChartPlanV1 plan, float alphaMult);

    void drawChartSinglePriceLine(WorkstationChartPlanV1 plan, float alphaMult);

    void drawChartLineSeries(WorkstationChartPlanV1 plan, float alphaMult);

    void drawChartMovingAverage(WorkstationMovingAverageGeometryV1 average, float alphaMult);

    void drawChartCrosshair(
        WorkstationChartPlanV1 plan, float cursorX, float cursorY, float alphaMult);
  }

  /** 把缓存几何提交到 OpenGL 流水线，保持逐方向颜色和批次顺序。 */
  private static final class GlWorkstationChartPaintTargetV1
      implements WorkstationChartPaintTargetV1 {
    @Override
    public void drawChartGrid(WorkstationChartPlanV1 plan, float alphaMult) {
      GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glLineWidth(runtimeLineWidth(1f));
      GL11.glBegin(GL11.GL_LINES);
      setWorkstationChartRgb(plan.gridRgb, alphaMult * 0.38f);
      drawChartVertices(plan.gridHorizontalVertices);
      setWorkstationChartRgb(plan.gridRgb, alphaMult * 0.24f);
      drawChartVertices(plan.gridVerticalVertices);
      GL11.glEnd();
      GL11.glPopAttrib();
    }

    @Override
    public void drawChartCandles(WorkstationChartPlanV1 plan, float alphaMult) {
      GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glLineWidth(runtimeLineWidth(1f));
      GL11.glBegin(GL11.GL_LINES);
      drawCandleWicks(plan.positiveCandles, plan.directionUpRgb, alphaMult);
      drawCandleWicks(plan.negativeCandles, plan.directionDownRgb, alphaMult);
      drawCandleWicks(plan.neutralCandles, plan.directionNeutralRgb, alphaMult);
      GL11.glEnd();
      GL11.glBegin(GL11.GL_QUADS);
      drawCandleBodies(plan.positiveCandles, plan.directionUpRgb, alphaMult);
      drawCandleBodies(plan.negativeCandles, plan.directionDownRgb, alphaMult);
      drawCandleBodies(plan.neutralCandles, plan.directionNeutralRgb, alphaMult);
      GL11.glEnd();
      GL11.glPopAttrib();
    }

    @Override
    public void drawChartSinglePriceLine(WorkstationChartPlanV1 plan, float alphaMult) {
      drawLine(
          plan.geometry.absoluteX,
          plan.singleLineY,
          plan.geometry.absoluteX + plan.geometry.chartWidth,
          plan.singleLineY,
          WORKSTATION_ACCENT,
          alphaMult);
    }

    @Override
    public void drawChartLineSeries(WorkstationChartPlanV1 plan, float alphaMult) {
      GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      setWorkstationChartRgb(plan.accentRgb, alphaMult);
      GL11.glLineWidth(runtimeLineWidth(2f));
      GL11.glBegin(GL11.GL_LINE_STRIP);
      drawChartVertices(plan.priceLineVertices);
      GL11.glEnd();
      GL11.glPopAttrib();
    }

    @Override
    public void drawChartMovingAverage(
        WorkstationMovingAverageGeometryV1 average, float alphaMult) {
      GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      setWorkstationChartRgb(average.rgb, alphaMult * 0.92f);
      GL11.glLineWidth(runtimeLineWidth(1.4f));
      int vertexOffset = 0;
      for (int runLength : average.runLengths) {
        GL11.glBegin(GL11.GL_LINE_STRIP);
        for (int index = 0; index < runLength; index++) {
          GL11.glVertex2f(average.vertices[vertexOffset++], average.vertices[vertexOffset++]);
        }
        GL11.glEnd();
      }
      GL11.glPopAttrib();
    }

    @Override
    public void drawChartCrosshair(
        WorkstationChartPlanV1 plan, float cursorX, float cursorY, float alphaMult) {
      drawLine(
          cursorX,
          plan.geometry.chartPlotBottom,
          cursorX,
          plan.geometry.chartTop,
          WORKSTATION_MUTED,
          alphaMult * 0.9f);
      drawLine(
          plan.geometry.absoluteX,
          cursorY,
          plan.geometry.absoluteX + plan.geometry.chartWidth,
          cursorY,
          WORKSTATION_MUTED,
          alphaMult * 0.9f);
    }

    private static void drawCandleWicks(
        WorkstationCandleGeometryV1 geometry, int rgb, float alphaMult) {
      setWorkstationChartRgb(rgb, alphaMult);
      drawChartVertices(geometry.wicks);
    }

    private static void drawCandleBodies(
        WorkstationCandleGeometryV1 geometry, int rgb, float alphaMult) {
      setWorkstationChartRgb(rgb, alphaMult);
      drawChartVertices(geometry.bodies);
    }

    private static void drawChartVertices(float[] vertices) {
      for (int offset = 0; offset < vertices.length; offset += 2) {
        GL11.glVertex2f(vertices[offset], vertices[offset + 1]);
      }
    }

    private static void setWorkstationChartRgb(int argb, float alpha) {
      GL11.glColor4f(
          ((argb >> 16) & 0xff) / 255f, ((argb >> 8) & 0xff) / 255f, (argb & 0xff) / 255f, alpha);
    }
  }

  private static final WorkstationChartPaintTargetV1 GL_WORKSTATION_CHART_PAINT_TARGET =
      new GlWorkstationChartPaintTargetV1();

  /** 按蜡烛索引顺序预计算一个方向的影线与实体顶点，稳态不再逐蜡烛计算坐标。 */
  private static WorkstationCandleGeometryV1 buildWorkstationCandleGeometry(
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
  private static WorkstationMovingAverageGeometryV1 buildWorkstationMovingAverageGeometry(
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

  private void drawTechnicalIndicator(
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

  private void drawMacd(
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
      Color color = value >= 0L ? session.directionUp : session.directionDown;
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

  private void pollChartPointerInput() {
    if (!session.isCommodityWorkspaceActive()) {
      session.chartDragActive = false;
      session.chartCrosshairVisible = false;
      return;
    }
    if (!session.workstationChartVisible
        || (!session.displaySnapshot().isPresent() && !session.isCommodityWorkspaceActive())
        || session.workstationChartInstrumentId == null
        || lastChartDrawWidth <= 0f
        || lastChartDrawHeight <= 0f) {
      session.chartDragActive = false;
      session.clearChartHover();
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> candles = session.currentChartCandles();
    if (candles.isEmpty()) {
      session.chartDragActive = false;
      session.clearChartHover();
      return;
    }
    session.ensureChartViewport(session.workstationChartInstrumentId, candles.size());
    float mouseX = Mouse.getX();
    float mouseY = Mouse.getY();
    boolean hovered =
        mouseX >= lastChartDrawX
            && mouseX <= lastChartDrawX + lastChartDrawWidth
            && mouseY >= lastChartDrawBottom
            && mouseY <= lastChartDrawBottom + lastChartDrawHeight;
    session.chartCrosshairVisible = hovered;
    if (hovered) {
      session.chartCrosshairX =
          Math.max(lastChartDrawX, Math.min(lastChartDrawX + lastChartDrawWidth, mouseX));
      session.chartCrosshairY =
          Math.max(
              lastChartDrawBottom, Math.min(lastChartDrawBottom + lastChartDrawHeight, mouseY));
      updateChartHoverData(candles, session.chartCrosshairX, session.chartCrosshairY);
      refreshChartReadoutLabel();
    } else if (!session.chartDragActive) {
      session.chartHoveredCandleIndex = -1;
      refreshChartReadoutLabel();
    }
    boolean leftDown = Mouse.isButtonDown(0);
    if (hovered && leftDown && !session.chartDragActive) {
      session.chartDragActive = true;
      session.chartDragLastPointerX = mouseX;
    } else if (!leftDown) {
      if (session.chartDragActive) {
        session.chartDragActive = false;
        rebuildWorkstationRegion(WorkstationRegionId.CHART);
      }
    }
    if (!session.chartDragActive) {
      return;
    }
    float deltaX = mouseX - session.chartDragLastPointerX;
    session.chartDragLastPointerX = mouseX;
    if (deltaX == 0) {
      return;
    }
    float pixelsPerPoint =
        lastChartDrawWidth / Math.max(1f, session.chartViewport.visiblePointCount() - 1f);
    int points = Math.max(1, Math.round(Math.abs(deltaX) / pixelsPerPoint));
    PriceChartViewportV1 next =
        deltaX > 0
            ? session.chartViewport.panOlder(points)
            : session.chartViewport.panNewer(points);
    if (!next.equals(session.chartViewport)) {
      session.chartViewport = next;
      if (hovered) {
        updateChartHoverData(candles, session.chartCrosshairX, session.chartCrosshairY);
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
        session.visibleChartCandles(candles);
    float xRatio =
        Math.max(0f, Math.min(1f, (mouseX - lastChartDrawX) / Math.max(1f, lastChartDrawWidth)));
    if (session.chartMode == ChartMode.LINE) {
      int index =
          Math.min(
              visibleCandles.size() - 1,
              Math.round(xRatio * Math.max(0, visibleCandles.size() - 1)));
      session.chartHoveredCandleIndex = index;
      long value = visibleCandles.get(index).close();
      session.chartHoverOpenRaw = value;
      session.chartHoverHighRaw = value;
      session.chartHoverLowRaw = value;
      session.chartHoverCloseRaw = value;
      return;
    }
    float spacing = PriceChartBarGeometryV1.spacing(lastChartDrawWidth, visibleCandles.size());
    float plotStart = lastChartDrawX;
    if (mouseX < plotStart) {
      session.chartHoveredCandleIndex = -1;
      return;
    }
    int index =
        Math.min(
            visibleCandles.size() - 1,
            (int) Math.floor((mouseX - plotStart) / Math.max(1f, spacing)));
    PriceChartProjectedSeriesV1.CandleV1 candle = visibleCandles.get(Math.max(0, index));
    session.chartHoveredCandleIndex = index;
    session.chartHoverOpenRaw = candle.open();
    session.chartHoverHighRaw = candle.high();
    session.chartHoverLowRaw = candle.low();
    session.chartHoverCloseRaw = candle.close();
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
    if (session.chartEventSnapshot != snapshot
        || !Objects.equals(session.chartEventInstrumentId, instrumentId)
        || session.chartEventPeriod != session.chartPeriod
        || session.chartEventStartIndex != startIndex
        || session.chartEventEndExclusive != endExclusive) {
      session.chartEventSnapshot = snapshot;
      session.chartEventInstrumentId = instrumentId;
      session.chartEventPeriod = session.chartPeriod;
      session.chartEventStartIndex = startIndex;
      session.chartEventEndExclusive = endExclusive;
      session.chartEventMarkerCache =
          PriceChartEventMarkerProjectionV1.project(
              visibleCandles, session.chartEventInputs(snapshot, instrumentId));
    }
    GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT);
    GL11.glDisable(GL11.GL_TEXTURE_2D);
    GL11.glEnable(GL11.GL_BLEND);
    GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
    GL11.glBegin(GL11.GL_TRIANGLES);
    for (PriceChartEventMarkerProjectionV1.MarkerV1 marker : session.chartEventMarkerCache) {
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
              ? session.directionBuy
              : marker.netPressureBps() < 0L ? session.directionSell : WORKSTATION_ACCENT;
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
    if (session.chartOverlaySnapshot != snapshot
        || !Objects.equals(session.chartOverlayInstrumentId, instrumentId)
        || session.chartOverlayPointCount != visibleCandles.size()
        || session.chartOverlayTick != currentTick
        || session.chartOverlayPeriod != session.chartPeriod) {
      Optional<FillStagedCommitMarketStateV1> market =
          TradingTerminalSessionController.marketForInstrument(snapshot, instrumentId);
      long currentDayId = market.map(value -> value.snapshot().dayId()).orElse(-1L);
      session.chartOverlaySnapshot = snapshot;
      session.chartOverlayInstrumentId = instrumentId;
      session.chartOverlayPointCount = visibleCandles.size();
      session.chartOverlayTick = currentTick;
      session.chartOverlayPeriod = session.chartPeriod;
      session.chartOverlayCache =
          currentDayId < 0L
              ? Collections.<PriceChartOverlayProjectionV1.OverlayV1>emptyList()
              : PriceChartOverlayProjectionV1.project(
                  instrumentId,
                  currentDayId,
                  currentTick,
                  session.chartOverlayInputs(snapshot, instrumentId));
    }
    List<PriceChartOverlayProjectionV1.OverlayV1> overlays = session.chartOverlayCache;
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

  private Color chartOverlayColor(PriceChartOverlayProjectionV1.Kind kind) {
    switch (kind) {
      case CURRENT_PRICE:
        return WORKSTATION_ACCENT;
      case POSITION_COST:
        return WORKSTATION_INFO;
      case LIQUIDATION:
      case RISK_FILL:
        return session.directionSell;
      case STOP_TRIGGER:
        return WORKSTATION_WARM;
      case TAKE_PROFIT:
        return session.directionBuy;
      case LIMIT_BUY:
      case BUY_FILL:
        return session.directionBuy;
      case LIMIT_SELL:
      case SELL_FILL:
        return session.directionSell;
      default:
        throw new AssertionError("unreachable chart overlay kind");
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

  private void refreshChartIndicatorLegendLabel() {
    if (chartIndicatorLegendLabel == null) {
      return;
    }
    String text = session.chartIndicatorLegendText();
    if (!text.equals(chartIndicatorLegendLabel.getText())) {
      chartIndicatorLegendLabel.setText(text);
    }
  }

  private void refreshChartReadoutLabel() {
    if (chartReadoutLabel == null
        || (!session.displaySnapshot().isPresent() && !session.isCommodityWorkspaceActive())) {
      return;
    }
    String text = session.chartReadoutText();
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
    List<PriceChartAxisModelV1.AxisTickV1> ticks = session.visibleChartAxisTicks(visibleCandles);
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

  private void refreshChartAxisLabels() {
    if (chartAxisLabels.isEmpty()
        || (!session.displaySnapshot().isPresent() && !session.isCommodityWorkspaceActive())
        || session.workstationChartInstrumentId == null) {
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = session.currentChartCandles();
    if (allCandles.isEmpty()) {
      return;
    }
    session.ensureChartViewport(session.workstationChartInstrumentId, allCandles.size());
    List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles =
        session.visibleChartCandles(allCandles);
    List<PriceChartAxisModelV1.AxisTickV1> ticks = session.visibleChartAxisTicks(visibleCandles);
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
  private void refreshChartPriceAxisLabels() {
    if (chartPriceAxisLabels.size() != 3
        || (!session.displaySnapshot().isPresent() && !session.isCommodityWorkspaceActive())
        || session.workstationChartInstrumentId == null) {
      return;
    }
    List<PriceChartProjectedSeriesV1.CandleV1> allCandles = session.currentChartCandles();
    if (allCandles.isEmpty()) {
      return;
    }
    session.ensureChartViewport(session.workstationChartInstrumentId, allCandles.size());
    PriceChartRenderSeriesV1 series = session.chartRenderSeries(allCandles);
    PriceChartPriceViewportV1.RangeV1 range = session.chartPriceRange(series);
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

  private String chartHelpText() {
    return session.chartPeriodText()
        + "  |  "
        + session.label("sxb.ui.chart.help", "Ctrl+wheel XY · Shift+wheel X · wheel Y · drag");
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
    int readState = session.readRuntimeSnapshot();
    if (readState != TradingTerminalSessionController.RUNTIME_READ_AVAILABLE) {
      if (text != null) {
        boolean unavailable =
            readState == TradingTerminalSessionController.RUNTIME_READ_UNAVAILABLE;
        text.addPara(
            session.label(
                unavailable ? "sxb.ui.runtime.unavailable" : "sxb.ui.runtime.error",
                unavailable
                    ? "The trading service is temporarily unavailable."
                    : "The trading service status is temporarily unreadable."),
            Color.ORANGE);
      }
      // 返回空值会主动禁用预览、提交和撤单选项；回退到旧快照会让玩家基于运行时已无法证明有效的状态交易。
      return Optional.empty();
    }
    CommittedSnapshotV1 snapshot = session.runtimeSnapshot.get();
    TradingRuntimeSessionV1 runtime = session.renderedRuntime.get();
    if (text != null) {
      CashTradingAccountReadViewV1 account = snapshot.account();
      Optional<FillStagedCommitMarketStateV1> market = session.selectedMarket(snapshot);
      int positions = snapshot.positionLots().size();
      int activeOrders = snapshot.activeOrders().size();
      text.addPara(
          session.label("sxb.ui.runtime.section", "Trading session")
              + " | "
              + session.label("sxb.ui.status.data", "DATA")
              + " "
              + session.workstationDataStateText(),
          Color.CYAN);
      if (session.showsAccountSummary()) {
        text.addPara(
            session.label("sxb.ui.runtime.account", "Account")
                + " | "
                + session.label("sxb.ui.runtime.cash_balance", "Cash balance")
                + ": "
                + session.money(account.cashFree().minorUnits())
                + " | "
                + session.label("sxb.ui.runtime.reserved", "Reserved cash")
                + ": "
                + session.money(account.orderReserved().minorUnits())
                + " | "
                + session.label("sxb.ui.runtime.position_value", "Position value")
                + ": "
                + session.money(snapshot.positionValueMinorUnits()));
        text.addPara(
            session.label("sxb.ui.runtime.positions", "Position lots")
                + ": "
                + positions
                + " | "
                + session.label("sxb.ui.runtime.active_orders", "Active orders")
                + ": "
                + activeOrders);
      }
      if (session.showsRisk()) {
        renderRisk(text, snapshot);
      }
      if (session.navigation.current() == WorkspaceId.MARKETS
          && session.assetFilter != AssetFilter.FUTURES
          && snapshot.markets().size() > 1) {
        renderMarketDirectory(text, snapshot);
      }
      if (session.assetFilter == AssetFilter.FUTURES) {
        renderCommodityDirectoryText(text);
      }
      if (session.isCommodityDetailActive()) {
        renderCommodityQuoteText(text);
      } else if (!session.isCommodityWorkspaceActive()
          && market.isPresent()
          && session.showsQuote()) {
        FillStagedCommitMarketStateV1 state = market.get();
        text.addPara(
            session.label("sxb.ui.runtime.instrument", "Instrument")
                + ": "
                + session.instrumentDisplayName(state.snapshot().instrumentId())
                + " | "
                + session.label("sxb.ui.runtime.reference_price", "Reference price")
                + ": "
                + session.money(state.snapshot().cleanMark().raw())
                + " | "
                + session.label("sxb.ui.runtime.bid", "Bid")
                + ": "
                + session.money(state.snapshot().bid().raw())
                + " | "
                + session.label("sxb.ui.runtime.ask", "Ask")
                + ": "
                + session.money(state.snapshot().ask().raw()));
        renderPriceChange(text, snapshot, state);
      }
      if (session.navigation.current() == WorkspaceId.COMPANY_RESEARCH) {
        renderCompanyResearch(text, snapshot, runtime);
      }
      if (session.showsOrders()) {
        renderActiveOrders(text, snapshot.activeOrders());
      }
      if (session.navigation.current() == WorkspaceId.ORDERS) {
        renderRecentFills(text, snapshot.account().recentFills());
      }
    }
    return session.runtimeSnapshot;
  }

  private void renderCompanyResearch(
      TextPanelAPI text, CommittedSnapshotV1 runtimeState, TradingRuntimeSessionV1 runtime) {
    Optional<CompanyCatalogEntryV1> catalogCompany = session.selectedCatalogCompanyEntry();
    if (catalogCompany.isPresent()) {
      CompanyCatalogEntryV1 entry = catalogCompany.get();
      text.addPara(
          session.catalogCompanyDisplayName(entry, session.localization.requestedLocale()),
          Color.CYAN);
      text.addPara(
          session.productLabel(
              "sxb.ui.company.catalog_unavailable",
              "Catalog candidate only. No listed instrument, market, equity or news evidence "
                  + "exists in the current save.",
              "仅为目录候选；当前存档没有对应的上市标的、市场、股本或资讯证据。"),
          Color.LIGHT_GRAY);
      return;
    }
    Optional<FillStagedCommitMarketStateV1> market = session.selectedMarket(runtimeState);
    if (market.isPresent()) {
      text.addPara(
          session.label("sxb.ui.company.subject", "Research subject")
              + ": "
              + session.instrumentDisplayName(market.get().snapshot().instrumentId()),
          Color.CYAN);
      renderCompanyLifecycle(text, runtimeState, market.get());
    }
    if (!session.snapshot.isPresent()) {
      text.addPara(
          session.label(
              "sxb.ui.company.economy_unavailable", "Campaign company evidence is unavailable."),
          Color.ORANGE);
      return;
    }
    GameEconomySnapshot economy = session.snapshot.get();
    text.addPara(
        session.label("sxb.ui.company.classified_industries", "Classified industries")
            + ": "
            + economy.classification().classifiedCount()
            + " | "
            + session.label("sxb.ui.company.unclassified_industries", "Unclassified")
            + ": "
            + economy.classification().unclassifiedCount()
            + " | "
            + session.label("sxb.ui.company.classification_conflicts", "Conflicts")
            + ": "
            + economy.classification().conflictCount());
    if (!economy.industryIds().isEmpty()) {
      text.addPara(
          session.label("sxb.ui.company.detected_industries", "Detected industries")
              + ": "
              + joinLimited(economy.industryIds(), session.displaySettings.visibleIndustryLimit()));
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
          session.label(
              "sxb.ui.company.position_unavailable", "Committed position quantity is unavailable."),
          Color.ORANGE);
      return;
    }
    boolean companyPresent = session.companyForInstrumentPresentation(instrumentId) != null;
    text.addPara(
        session.label("sxb.ui.company.lifecycle_status", "Lifecycle")
            + ": "
            + session.instrumentStatusText(lifecycle.instrumentStatus())
            + (companyPresent ? "" : " (market-only)")
            + " | "
            + session.label("sxb.ui.company.execution_status", "Execution")
            + ": "
            + session.availabilityText(lifecycle.availability())
            + " | "
            + session.label("sxb.ui.company.position_units", "Position")
            + ": "
            + positionUnits.getAsLong()
            + " | "
            + session.label("sxb.ui.company.active_orders", "Active orders")
            + ": "
            + lifecycle.activeOrderCount());
    if (lifecycle.blockedByActiveOrders()) {
      text.addPara(
          session.label(
              "sxb.ui.company.settlement_blocked_orders",
              "Cash settlement is blocked by active orders."),
          Color.ORANGE);
    } else if (lifecycle.cashSettlementReady()) {
      text.addPara(
          session.label(
              "sxb.ui.company.settlement_ready",
              "Position is ready for the cash-termination workflow."),
          Color.YELLOW);
    } else if (lifecycle.noResidualPosition()) {
      text.addPara(
          session.label(
              "sxb.ui.company.settlement_no_position",
              "No player position remains for termination settlement."),
          Color.LIGHT_GRAY);
    } else if (lifecycle.settled()) {
      text.addPara(
          session.label("sxb.ui.company.settlement_settled", "Instrument settlement is complete."),
          Color.GREEN);
    }
  }

  private void renderCommodityDirectoryText(TextPanelAPI text) {
    text.addPara(
        session.productLabel("sxb.ui.commodity.list.title", "COMMODITIES", "商品"), Color.CYAN);
    if (!session.productQuoteProvider.isPresent()) {
      text.addPara(
          session.productLabel(
              "sxb.ui.commodity.provider_unavailable",
              "Commodity quote provider is unavailable.",
              "商品报价接口不可用。"),
          Color.ORANGE);
      return;
    }
    if (!session.productQuoteView.isPresent()) {
      text.addPara(
          session.productQuoteReadError == null
              ? session.productLabel(
                  "sxb.ui.commodity.collecting",
                  "Collecting real commodity quotes. No synthetic rows are shown.",
                  "正在收集真实商品报价，不显示合成数据。")
              : session.productQuoteReadError,
          Color.LIGHT_GRAY);
      return;
    }
    for (ProductQuoteUiProvider.ProductQuoteV1 quote :
        TradingTerminalSessionController.limited(
            session.productQuoteView.get().quotes(),
            session.displaySettings.visibleMarketLimit())) {
      text.addPara(
          session.commodityDisplayName(quote.key())
              + " | "
              + session.productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
              + " "
              + TradingTerminalSessionController.commodityTickText(quote.gameDay(), quote.tick())
              + " | "
              + session.productLabel("sxb.ui.runtime.bid", "BID", "买价")
              + " "
              + session.optionalPriceText(quote.bidRaw())
              + " | "
              + session.productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
              + " "
              + session.optionalPriceText(quote.askRaw())
              + " | "
              + session.productLabel("sxb.ui.commodity.mid", "MID", "中间价")
              + " "
              + TradingTerminalSessionController.priceText(Price.ofRaw(quote.midRaw()))
              + " | "
              + session.productLabel("sxb.ui.commodity.markets", "MARKETS", "参与市场")
              + " "
              + quote.marketCount(),
          Color.LIGHT_GRAY);
    }
  }

  private void renderCommodityQuoteText(TextPanelAPI text) {
    Optional<ProductQuoteUiProvider.ProductQuoteV1> selected = session.selectedCommodityQuote();
    if (!selected.isPresent()) {
      text.addPara(
          session.productQuoteReadError == null
              ? session.productLabel(
                  "sxb.ui.commodity.read_unavailable",
                  "The selected commodity quote is unavailable.",
                  "所选商品报价不可用。")
              : session.productQuoteReadError,
          Color.ORANGE);
      return;
    }
    ProductQuoteUiProvider.ProductQuoteV1 quote = selected.get();
    text.addPara(session.commodityDisplayName(quote.key()), Color.CYAN);
    text.addPara(
        session.productLabel("sxb.ui.commodity.column.day_tick", "DAY/TICK", "日/TICK")
            + " "
            + TradingTerminalSessionController.commodityTickText(quote.gameDay(), quote.tick())
            + " | "
            + session.productLabel("sxb.ui.runtime.bid", "BID", "买价")
            + " "
            + session.optionalPriceText(quote.bidRaw())
            + " | "
            + session.productLabel("sxb.ui.runtime.ask", "ASK", "卖价")
            + " "
            + session.optionalPriceText(quote.askRaw())
            + " | "
            + session.productLabel("sxb.ui.commodity.mid", "MID", "中间价")
            + " "
            + TradingTerminalSessionController.priceText(Price.ofRaw(quote.midRaw())),
        Color.LIGHT_GRAY);
    text.addPara(
        session.productLabel("sxb.ui.commodity.markets", "MARKETS", "参与市场")
            + " "
            + quote.marketCount()
            + " | "
            + session.productLabel("sxb.ui.commodity.real_daily_bars", "REAL DAILY BARS", "真实日线")
            + " "
            + (session.productQuoteView.isPresent()
                ? session.productQuoteView.get().history().size()
                : 0),
        Color.LIGHT_GRAY);
    text.addPara(
        session.productLabel("sxb.ui.commodity.quantity", "QUANTITY", "数量")
            + " "
            + session.commodityQuantityDraft
            + " | "
            + session.productLabel("sxb.ui.commodity.cash_settled", "CASH-SETTLED", "现金结算"),
        Color.CYAN);
    Optional<LiveRuntimeClientV1.CommodityBookPositionV1> position =
        session.selectedCommodityPosition();
    if (position.isPresent()) {
      text.addPara(
          session.productLabel("sxb.ui.commodity.position", "LONG POSITION", "多头持仓")
              + " "
              + position.get().quantity().units()
              + " | "
              + session.productLabel("sxb.ui.commodity.entry", "ENTRY", "开仓")
              + " "
              + TradingTerminalSessionController.priceText(position.get().entryPrice())
              + " | "
              + session.productLabel("sxb.ui.commodity.expiry", "EXPIRY", "到期")
              + " "
              + StarsectorCampaignTime.gameDate(position.get().contract().expiryGameDay()),
          Color.LIGHT_GRAY);
    } else if (session.commodityBookReadError != null) {
      text.addPara(session.commodityBookReadError, Color.GRAY);
    }
    if (session.commodityPreview.isPresent()) {
      LiveRuntimeClientV1.CommodityTradePreviewV1 preview = session.commodityPreview.get();
      text.addPara(
          (session.commodityPreviewClose
                  ? session.productLabel(
                      "sxb.ui.commodity.close_preview", "FIFO CLOSE PREVIEW", "FIFO 平仓预览")
                  : session.productLabel(
                      "sxb.ui.commodity.open_preview", "LONG OPEN PREVIEW", "多头开仓预览"))
              + " | "
              + session.productLabel("sxb.ui.commodity.notional", "NOTIONAL", "名义金额")
              + " "
              + session.money(preview.notional().minorUnits())
              + " | "
              + session.productLabel("sxb.ui.commodity.fee", "FEE", "手续费")
              + " "
              + session.money(preview.fee().minorUnits())
              + " | "
              + session.productLabel("sxb.ui.commodity.cash_delta", "CASH", "现金变化")
              + " "
              + session.signedMoney(preview.cashDelta().minorUnits()),
          Color.CYAN);
    }
    if (session.commodityActionMessage != null) {
      text.addPara(
          session.commodityActionMessage,
          session.commodityActionMessageError ? Color.ORANGE : Color.GREEN);
    }
  }

  private void renderMarketDirectory(TextPanelAPI text, CommittedSnapshotV1 runtimeState) {
    text.addPara(session.label("sxb.ui.runtime.markets", "Available markets"), Color.CYAN);
    for (String instrumentId :
        TradingTerminalSessionController.limited(
            new ArrayList<String>(runtimeState.markets().keySet()),
            session.displaySettings.visibleMarketLimit())) {
      FillStagedCommitMarketStateV1 market = runtimeState.markets().get(instrumentId);
      String marker = instrumentId.equals(session.selectedInstrumentId) ? "> " : "  ";
      text.addPara(
          marker
              + session.instrumentDisplayName(instrumentId)
              + " | "
              + session.label("sxb.ui.runtime.bid", "Bid")
              + ": "
              + session.money(market.snapshot().bid().raw())
              + " | "
              + session.label("sxb.ui.runtime.ask", "Ask")
              + ": "
              + session.money(market.snapshot().ask().raw())
              + " | "
              + session.instrumentStatusText(market.instrumentStatus())
              + " | "
              + session.availabilityText(market.availability()));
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
        session.label("sxb.ui.runtime.change", "Change") + ": " + sign + session.money(delta),
        directionColor(delta));
  }

  private Color directionColor(long delta) {
    if (delta == 0L) {
      return Color.LIGHT_GRAY;
    }
    return delta > 0L ? session.directionUp : session.directionDown;
  }

  private void renderRisk(TextPanelAPI text, CommittedSnapshotV1 snapshot) {
    Optional<RiskAccountProjectionReadViewV1> projectionOptional =
        session.riskAccountProjection(snapshot);
    if (!projectionOptional.isPresent()) {
      text.addPara(
          session.label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + session.label("sxb.ui.risk.unavailable", "Risk projection unavailable"),
          Color.ORANGE);
      return;
    }
    RiskAccountProjectionReadViewV1 projection = projectionOptional.get();
    if (!projection.riskSnapshot().isPresent()) {
      text.addPara(
          session.label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + session.riskUnavailableReasonText(projection.unavailableReason()),
          Color.ORANGE);
    } else {
      StockRiskSnapshotV1 risk = projection.riskSnapshot().get();
      text.addPara(
          session.label("sxb.ui.runtime.risk", "Risk")
              + ": "
              + session.riskStatusText(risk.status())
              + " | "
              + session.label("sxb.ui.runtime.margin_ratio", "Margin ratio")
              + ": "
              + session.marginRatioText(risk)
              + " | "
              + session.label("sxb.ui.risk.margin_equity", "Margin equity")
              + ": "
              + session.money(risk.marginEquity().minorUnits())
              + " | "
              + session.label("sxb.ui.runtime.available_margin", "Available margin")
              + ": "
              + session.money(risk.availableMargin().minorUnits()),
          riskColor(risk.status()));
      text.addPara(
          session.label("sxb.ui.risk.gross_exposure", "Gross exposure")
              + ": "
              + session.money(risk.grossExposure().minorUnits())
              + " | "
              + session.label("sxb.ui.risk.initial_margin", "Initial margin")
              + ": "
              + session.money(risk.initialMargin().minorUnits())
              + " | "
              + session.label("sxb.ui.risk.maintenance_margin", "Maintenance margin")
              + ": "
              + session.money(risk.maintenanceMargin().minorUnits()),
          Color.LIGHT_GRAY);
    }
    if (projection.borrowDataUnavailable()) {
      text.addPara(
          session.label("sxb.ui.risk.borrow_unavailable", "Borrow data could not be read."),
          Color.ORANGE);
    } else if (session.selectedInstrumentId == null) {
      text.addPara(
          session.label(
              "sxb.ui.risk.select_instrument",
              "Select an instrument to inspect its borrow market."),
          Color.LIGHT_GRAY);
    } else if (projection.borrowPools().isEmpty()) {
      text.addPara(
          session.label("sxb.ui.risk.borrow_empty", "No borrow pool for the selected instrument."),
          Color.LIGHT_GRAY);
    } else {
      text.addPara(
          session.label("sxb.ui.risk.borrow", "Borrow")
              + ": "
              + session.label("sxb.ui.risk.recalled", "Recalled")
              + " "
              + projection.recalledContractCount()
              + " | "
              + session.label("sxb.ui.risk.buy_in", "Buy-in")
              + " "
              + projection.buyInRequiredContractCount(),
          projection.buyInRequiredContractCount() > 0L ? Color.ORANGE : Color.LIGHT_GRAY);
      text.addPara(
          session.label("sxb.ui.risk.contracts", "Visible contracts")
              + ": "
              + projection.borrowContracts().size(),
          Color.LIGHT_GRAY);
    }
    text.addPara(
        session.label("sxb.ui.risk.active_orders", "Active risk orders")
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

  private void renderActiveOrders(TextPanelAPI text, List<OrderReadViewV1> activeOrders) {
    if (activeOrders.isEmpty()) {
      return;
    }
    text.addPara(session.label("sxb.ui.orders.section", "Working orders"), Color.CYAN);
    for (OrderReadViewV1 view :
        TradingTerminalSessionController.limited(
            activeOrders, session.displaySettings.visibleOrderLimit())) {
      long filled =
          Math.subtractExact(
              view.order().requestedQuantity().units(), view.order().remainingQuantity().units());
      StringBuilder line =
          new StringBuilder("  ")
              .append(session.sideText(view.order().side()))
              .append(" ")
              .append(session.orderTypeText(view.order().orderType()))
              .append("  ")
              .append(session.instrumentDisplayName(view.order().instrumentId()))
              .append("  ")
              .append(session.label("sxb.ui.orders.filled", "已成交"))
              .append(" ")
              .append(filled)
              .append(" / ")
              .append(view.order().requestedQuantity().units());
      view.order()
          .limitPrice()
          .ifPresent(
              price ->
                  line.append(" | ")
                      .append(session.label("sxb.ui.orders.limit", "Limit"))
                      .append(" ")
                      .append(session.money(price.raw())));
      view.order()
          .triggerPrice()
          .ifPresent(
              price ->
                  line.append(" | ")
                      .append(session.label("sxb.ui.orders.trigger", "Trigger"))
                      .append(" ")
                      .append(session.money(price.raw())));
      line.append(" | ").append(session.orderStatusText(view.order().status()));
      text.addPara(line.toString());
    }
  }

  private void renderRecentFills(
      TextPanelAPI text, List<CashTradingAccountReadViewV1.FillV1> fills) {
    if (fills.isEmpty()) {
      return;
    }
    text.addPara(session.label("sxb.ui.orders.fills", "Recent fills"), Color.CYAN);
    for (CashTradingAccountReadViewV1.FillV1 fill :
        TradingTerminalSessionController.limited(
            fills, session.displaySettings.visibleFillLimit())) {
      text.addPara(
          "  "
              + session.sideText(fill.side())
              + " "
              + session.instrumentDisplayName(fill.instrumentId())
              + " "
              + fill.quantity().units()
              + " @ "
              + session.money(fill.fillPrice().raw())
              + " | "
              + session.label("sxb.ui.orders.fee", "Fee")
              + " "
              + session.optionalMoney(fill.feeMinorUnits())
              + " | "
              + session.label("sxb.ui.orders.realized_pnl", "Realized P&L")
              + " "
              + session.optionalSignedMoney(fill.realizedPnlMinorUnits())
              + " | "
              + session.label("sxb.ui.orders.fill_tick", "Tick")
              + " "
              + fill.transactionTick());
    }
  }

  private void renderFeedback(TextPanelAPI text) {
    if (session.feedback == null || session.feedback.isEmpty()) {
      return;
    }
    text.addPara(session.feedback, session.feedbackError ? Color.ORANGE : Color.GREEN);
  }

  private void openCustomQuantityDialog(CashOrderTicketFactoryV1.TicketType ticketType) {
    if (routeLegacyStockDialogToNativeTicket(ticketType, false)) {
      return;
    }
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            240f,
            session.label("sxb.ui.input.quantity_title", "Order quantity"),
            session.label("sxb.ui.input.quantity_prompt", "Enter a whole number of units."),
            Long.toString(session.tradingSettings.primaryOrderQuantity()),
            session.label("sxb.ui.command.submit", "Confirm"),
            session.label("sxb.ui.command.cancel", "Cancel"),
            session.label(
                "sxb.ui.input.invalid",
                "The value is invalid. Check the amount, quantity, and decimal places."),
            value ->
                session.submitTicket(
                    ticketType,
                    TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parseQuantity(value)));
    input.setOnDismissed(this::restoreWorkstationAfterInput);
    dialog.showCustomVisualDialog(460f, 280f, input);
  }

  private void openCustomPriceDialog(CashOrderTicketFactoryV1.TicketType ticketType) {
    if (routeLegacyStockDialogToNativeTicket(ticketType, true)) {
      return;
    }
    Optional<CommittedSnapshotV1> current = session.runtimeSnapshot;
    if (!current.isPresent() || !session.selectedMarket(current.get()).isPresent()) {
      session.setFeedback(
          session.label("sxb.ui.order.no_market", "No committed market is available."), true);
      render();
      return;
    }
    FillStagedCommitMarketStateV1 market = session.selectedMarket(current.get()).get();
    String initialPrice =
        TradingTerminalSessionController.priceText(
            ticketType == CashOrderTicketFactoryV1.TicketType.LIMIT_SELL
                ? market.snapshot().ask()
                : market.snapshot().bid());
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            300f,
            session.label("sxb.ui.input.order_ticket_title", "Custom order ticket"),
            session.label("sxb.ui.input.quantity_prompt", "Enter a whole number of units."),
            Long.toString(session.tradingSettings.primaryOrderQuantity()),
            session.label(
                "sxb.ui.input.price_prompt", "Enter a price with up to four decimal places."),
            initialPrice,
            session.label("sxb.ui.command.submit", "Confirm"),
            session.label("sxb.ui.command.cancel", "Cancel"),
            session.label(
                "sxb.ui.input.invalid",
                "The value is invalid. Check the amount, quantity, and decimal places."),
            (quantityText, priceText) ->
                session.submitCustomTicket(
                    ticketType,
                    TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parseQuantity(
                        quantityText),
                    TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parsePrice(priceText)));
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
    if (!session.nativeWorkstation) {
      return false;
    }
    switch (ticketType) {
      case MARKET_BUY:
        session.ticketSide = TicketSide.BUY;
        session.ticketMode = TicketMode.MARKET;
        session.ticketFinancing = TicketFinancing.CASH;
        break;
      case MARKET_SELL:
        session.ticketSide = TicketSide.SELL;
        session.ticketMode = TicketMode.MARKET;
        session.ticketFinancing = TicketFinancing.CASH;
        break;
      case LIMIT_BUY:
        session.ticketSide = TicketSide.BUY;
        session.ticketMode = TicketMode.LIMIT;
        session.ticketFinancing = TicketFinancing.CASH;
        break;
      case LIMIT_SELL:
        session.ticketSide = TicketSide.SELL;
        session.ticketMode = TicketMode.LIMIT;
        session.ticketFinancing = TicketFinancing.CASH;
        break;
      case STOP_SELL:
        session.ticketSide = TicketSide.SELL;
        session.ticketMode = TicketMode.STOP;
        session.ticketFinancing = TicketFinancing.CASH;
        break;
      case OPEN_SHORT_MARKET:
        session.ticketSide = TicketSide.SELL;
        session.ticketMode = TicketMode.MARKET;
        session.ticketFinancing = TicketFinancing.SHORT_OPEN;
        break;
      case OPEN_SHORT_LIMIT:
        session.ticketSide = TicketSide.SELL;
        session.ticketMode = TicketMode.LIMIT;
        session.ticketFinancing = TicketFinancing.SHORT_OPEN;
        break;
      case CLOSE_SHORT_MARKET:
        session.ticketSide = TicketSide.BUY;
        session.ticketMode = TicketMode.MARKET;
        session.ticketFinancing = TicketFinancing.SHORT_CLOSE;
        break;
      case CLOSE_SHORT_LIMIT:
        session.ticketSide = TicketSide.BUY;
        session.ticketMode = TicketMode.LIMIT;
        session.ticketFinancing = TicketFinancing.SHORT_CLOSE;
        break;
      default:
        throw new AssertionError("unreachable ticket type");
    }
    session.navigation = session.navigation.select(WorkspaceId.INSTRUMENT);
    session.workstationInspectorOpen = true;
    if (priceTarget && session.ticketMode != TicketMode.MARKET) {
      Optional<CommittedSnapshotV1> current = session.runtimeSnapshot;
      Optional<FillStagedCommitMarketStateV1> market =
          current.isPresent() ? session.selectedMarket(current.get()) : Optional.empty();
      if (!market.isPresent()) {
        session.setFeedback(
            session.label("sxb.ui.order.no_market", "No committed market is available."), true);
        render();
        return true;
      }
      session.orderPriceDraft =
          TradingTerminalSessionController.priceText(session.defaultConditionalPrice(market.get()));
      session.workstationRebuildPending = true;
      openNumericInput(NumericInputTarget.PRICE);
      return true;
    }
    session.workstationRebuildPending = true;
    openNumericInput(NumericInputTarget.QUANTITY);
    return true;
  }

  private void openCustomCreditsDialog(boolean deposit) {
    if (session.nativeWorkstation) {
      openNumericInput(
          deposit ? NumericInputTarget.CREDITS_DEPOSIT : NumericInputTarget.CREDITS_WITHDRAW);
      return;
    }
    long defaultAmount =
        deposit
            ? session.tradingSettings.walletDepositCredits()
            : session.tradingSettings.walletWithdrawalCredits();
    PlayerNumericInputDialog input =
        new PlayerNumericInputDialog(
            420f,
            240f,
            session.label("sxb.ui.input.credits_title", "Credit amount"),
            session.label("sxb.ui.input.credits_prompt", "Enter a whole number of credits."),
            Long.toString(defaultAmount),
            session.label("sxb.ui.command.submit", "Confirm"),
            session.label("sxb.ui.command.cancel", "Cancel"),
            session.label(
                "sxb.ui.input.invalid",
                "The value is invalid. Check the amount, quantity, and decimal places."),
            value -> {
              long credits =
                  TradingTerminalSessionController.PLAYER_NUMERIC_INPUT.parseCredits(value);
              if (deposit) {
                session.depositCredits(credits);
              } else {
                session.withdrawCredits(credits);
              }
            });
    input.setOnDismissed(this::restoreWorkstationAfterInput);
    dialog.showCustomVisualDialog(460f, 280f, input);
  }

  private void restoreWorkstationAfterInput() {
    if (!session.nativeWorkstation || dialog == null) {
      return;
    }
    try {
      // 输入 Modal 关闭后恢复主 VisualPanel，再复用原 CustomPanel 树。
      dialog.showVisualPanel();
      rebuildWorkstation();
      render();
    } catch (RuntimeException | LinkageError failure) {
      session.logUiWarning("native workstation restore failed; using text fallback", failure);
      deactivateWorkstationToTextFallback();
      render();
    }
  }

  private void renderPersistenceStatus(TextPanelAPI text) {
    PersistenceStatusSummaryV1 status = session.safePersistenceStatus();
    StringBuilder line = new StringBuilder();
    line.append(session.label("sxb.ui.status.save_state", "Save state"))
        .append(": ")
        .append(
            status.writeAllowed()
                ? session.label("sxb.ui.status.writable", "Writable")
                : session.label("sxb.ui.status.read_only", "Read-only"))
        .append(" | ")
        .append(session.label("sxb.ui.status.save_event", "Save event"))
        .append(": ")
        .append(session.persistenceSaveEventText(status.saveEvent()));
    boolean warning =
        !status.writePipelineEnabled() || status.saveEvent() == PersistenceSaveEventV1.SAVE_FAILED;
    text.addPara(line.toString(), warning ? Color.ORANGE : Color.LIGHT_GRAY);
  }

  private void renderSnapshot(TextPanelAPI text, GameEconomySnapshot value) {
    GameRuntimeIdentity identity = value.identity();
    text.addPara(
        session.label("sxb.ui.readonly.label.game", "Game")
            + ": "
            + identity.gameVersion()
            + "    "
            + session.label("sxb.ui.readonly.label.date", "Date")
            + ": "
            + identity.gameDate());
    text.addPara(
        session.label("sxb.ui.readonly.label.player", "Player")
            + ": "
            + identity.playerName()
            + "    "
            + session.label("sxb.ui.readonly.label.faction", "Faction")
            + ": "
            + identity.playerFaction()
            + "    "
            + session.label("sxb.ui.readonly.label.iron_mode", "Iron mode")
            + ": "
            + (identity.ironMode()
                ? session.label("sxb.ui.readonly.value.yes", "Yes")
                : session.label("sxb.ui.readonly.value.no", "No")));
    text.addPara(
        session.label("sxb.ui.readonly.label.seed", "Seed")
            + ": "
            + identity.campaignSeed()
            + "    "
            + session.label("sxb.ui.readonly.label.difficulty", "Difficulty")
            + ": "
            + identity.difficulty());
    text.addPara(
        session.label("sxb.ui.readonly.label.factions", "Factions")
            + ": "
            + value.factionCount()
            + "    "
            + session.label("sxb.ui.readonly.label.visible_markets", "Visible markets")
            + ": "
            + value.visibleMarketCount()
            + "    "
            + session.label("sxb.ui.readonly.label.hidden_markets", "Hidden markets")
            + ": "
            + value.hiddenMarketCount()
            + "    "
            + session.label("sxb.ui.readonly.label.condition_markets", "Condition-only markets")
            + ": "
            + value.conditionOnlyMarketCount()
            + "    "
            + session.label("sxb.ui.readonly.label.failed_reads", "Failed reads")
            + ": "
            + value.failedMarketCount());
    text.addPara(
        session.label("sxb.ui.readonly.label.industry_instances", "Industry instances")
            + ": "
            + value.industryInstanceCount()
            + "    "
            + session.label("sxb.ui.readonly.label.industry_types", "Industry types")
            + ": "
            + value.uniqueIndustryCount()
            + "    "
            + session.label("sxb.ui.readonly.label.economic_commodities", "Economic commodities")
            + ": "
            + value.economicCommodityCount());
    String classificationHash = value.classification().classificationHash();
    text.addPara(
        session.label("sxb.ui.readonly.label.semantic_classified", "Classified industries")
            + ": "
            + value.classification().classifiedCount()
            + "    "
            + session.label(
                "sxb.ui.readonly.label.semantic_unclassified", "Unclassified industries")
            + ": "
            + value.classification().unclassifiedCount()
            + "    "
            + session.label("sxb.ui.readonly.label.semantic_conflicts", "Classification conflicts")
            + ": "
            + value.classification().conflictCount()
            + "    "
            + session.label("sxb.ui.readonly.label.classification_hash", "Classification hash")
            + ": "
            + classificationHash.substring(0, Math.min(12, classificationHash.length())));
    if (!value.sourceModIds().isEmpty()) {
      text.addPara(
          session.label("sxb.ui.readonly.label.detected_mods", "Detected source mods")
              + ": "
              + joinLimited(value.sourceModIds(), session.displaySettings.visibleIndustryLimit()));
    }
    if (!session.displaySettings.showEconomyPreview()) {
      return;
    }
    text.addPara(
        session.label("sxb.ui.readonly.label.market_preview", "Market preview")
            + " ("
            + Math.min(session.displaySettings.visibleMarketLimit(), value.markets().size())
            + "/"
            + value.markets().size()
            + "):");
    if (value.markets().isEmpty()) {
      text.addPara(
          session.label(
              "sxb.ui.readonly.note.no_markets", "No visible economic markets are available."));
    } else {
      for (GameMarketObservation market :
          TradingTerminalSessionController.limited(
              value.markets(), session.displaySettings.visibleMarketLimit())) {
        text.addPara(formatMarket(market));
      }
    }
    if (!value.industryIds().isEmpty()) {
      text.addPara(
          session.label("sxb.ui.readonly.label.detected_industries", "Detected industry types")
              + ": "
              + joinLimited(value.industryIds(), session.displaySettings.visibleIndustryLimit())
              + "    "
              + session.label(
                  "sxb.ui.readonly.note.modded_retained",
                  "Modded and unknown identifiers are retained for compatibility."));
    }
  }

  private void configureOptions(Optional<CommittedSnapshotV1> current) {
    OptionPanelAPI options = dialog.getOptionPanel();
    options.clearOptions();
    if (current.isPresent()) {
      session.ensureSelectedMarket(current.get());
    }
    addWorkspaceOptions(options);
    addTestToolOptions(options);
    if (session.assetFilter == AssetFilter.FUTURES
        && (session.navigation.current() == WorkspaceId.MARKETS
            || session.navigation.current() == WorkspaceId.INSTRUMENT)) {
      addCommoditySelectionOptions(options);
      addCommodityActionOptions(options);
    }
    if (!session.isCommodityWorkspaceActive()
        && session.allowsEquityOrderActions()
        && current.isPresent()
        && (session.navigation.current() == WorkspaceId.MARKETS
            || session.navigation.current() == WorkspaceId.INSTRUMENT)) {
      addMarketSelectionOptions(options, current.get());
    }
    if (!session.isCommodityWorkspaceActive()
        && session.allowsEquityOrderActions()
        && current.isPresent()
        && session.navigation.current() == WorkspaceId.INSTRUMENT
        && session.selectedMarket(current.get()).isPresent()) {
      addTradeOptions(options, current);
    }
    if (current.isPresent() && session.navigation.current() == WorkspaceId.ACCOUNT) {
      WalletRecoverySnapshotV1 recoverySnapshot = session.walletRecoverySnapshot();
      if (recoverySnapshot.normalWalletOperationsAllowed()) {
        options.addOption(
            String.format(
                Locale.ROOT,
                session.label("sxb.ui.wallet.deposit_1000", "Deposit %s"),
                session.money(
                    Money.ofCredits(session.tradingSettings.walletDepositCredits()).minorUnits())),
            TradingTerminalSessionController.OPTION_DEPOSIT_ONE_THOUSAND);
        options.addOption(
            String.format(
                Locale.ROOT,
                session.label("sxb.ui.wallet.withdraw_1000", "Withdraw %s"),
                session.money(
                    Money.ofCredits(session.tradingSettings.walletWithdrawalCredits())
                        .minorUnits())),
            TradingTerminalSessionController.OPTION_WITHDRAW_ONE_THOUSAND);
        options.addOption(
            session.label("sxb.ui.wallet.custom_deposit", "Custom deposit"),
            TradingTerminalSessionController.OPTION_CUSTOM_DEPOSIT);
        options.addOption(
            session.label("sxb.ui.wallet.custom_withdraw", "Custom withdrawal"),
            TradingTerminalSessionController.OPTION_CUSTOM_WITHDRAW);
      }
    }
    if (current.isPresent() && session.navigation.current() == WorkspaceId.ORDERS) {
      options.addOption(
          session.label(
              session.terminalOrderHistory
                  ? "sxb.ui.orders.show_active"
                  : "sxb.ui.orders.show_history",
              session.terminalOrderHistory ? "Show working orders" : "Show order history"),
          TradingTerminalSessionController.OPTION_ORDER_HISTORY_TOGGLE);
      if (!session.terminalOrderHistory) {
        addCancelOptions(options, current.get());
      }
    }
    if (current.isPresent()
        && session.navigation.current() == WorkspaceId.COMPANY_RESEARCH
        && session.terminationSettlementReady(current.get())) {
      options.addOption(
          session.label(
              "sxb.ui.company.settle_termination",
              "Settle delisted position at the certified reference price"),
          TradingTerminalSessionController.OPTION_SETTLE_TERMINATION);
    }
    if (session.navigation.current() == WorkspaceId.DIAGNOSTICS) {
      options.addOption(
          session.label("sxb.ui.command.export_diagnostics", "Export diagnostics"),
          TradingTerminalSessionController.OPTION_EXPORT_DIAGNOSTICS);
    }
    String refresh = session.localization.text(TerminalLocalization.KEY_REFRESH, "Refresh");
    String close = session.localization.text(TerminalLocalization.KEY_CLOSE, "Close");
    options.addOption(refresh, TradingTerminalSessionController.OPTION_REFRESH);
    options.addOption(close, TradingTerminalSessionController.OPTION_CLOSE);
    dialog.setOptionOnEscape(close, TradingTerminalSessionController.OPTION_CLOSE);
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
      if (!session.displaySettings.canNavigateTo(workspace)) {
        continue;
      }
      String prefix = workspace == session.navigation.current() ? "> " : "";
      options.addOption(
          prefix + session.workspaceLabel(workspace),
          TradingTerminalSessionController.OPTION_WORKSPACE_PREFIX + workspace.id());
    }
  }

  private void addTestToolOptions(OptionPanelAPI options) {
    // 测试工具只出现在诊断工作区，保持正常交易页的紧凑布局；长期场景在对话框外持久化，并在此恢复。
    if (!session.testTools.enabled() || session.navigation.current() != WorkspaceId.DIAGNOSTICS) {
      return;
    }
    for (TerminalTestToolHost.Action action : session.testTools.actions()) {
      // SXB-RISK: 测试动作故意显示在生产终端选项旁，便于一次性存档快速铺量。修改由宿主执行，对话框本身不直接访问游戏对象。
      String actionLabel = session.label(action.labelKey(), action.fallbackLabel());
      Object[] formatArgs = action.formatArgs();
      if (formatArgs.length > 0) {
        actionLabel = String.format(Locale.ROOT, actionLabel, formatArgs);
      }
      options.addOption(
          actionLabel, TradingTerminalSessionController.OPTION_TEST_PREFIX + action.id());
    }
  }

  private void addMarketSelectionOptions(OptionPanelAPI options, CommittedSnapshotV1 current) {
    if (current.markets().size() <= 1) {
      return;
    }
    for (String instrumentId :
        TradingTerminalSessionController.limited(
            new ArrayList<String>(current.markets().keySet()),
            session.displaySettings.visibleMarketLimit())) {
      options.addOption(
          String.format(
              Locale.ROOT,
              session.label("sxb.ui.market.select", "Market: %s"),
              session.instrumentDisplayName(instrumentId)),
          TradingTerminalSessionController.OPTION_SELECT_MARKET_PREFIX + instrumentId);
    }
  }

  private void addCommoditySelectionOptions(OptionPanelAPI options) {
    if (!session.productQuoteView.isPresent()) {
      return;
    }
    for (ProductQuoteUiProvider.ProductQuoteV1 quote :
        TradingTerminalSessionController.limited(
            session.productQuoteView.get().quotes(),
            session.displaySettings.visibleMarketLimit())) {
      String selected =
          session.selectedCommodityKey != null && session.selectedCommodityKey.equals(quote.key())
              ? "> "
              : "";
      options.addOption(
          String.format(
              Locale.ROOT,
              selected + session.productLabel("sxb.ui.commodity.select", "Commodity: %s", "商品：%s"),
              session.commodityDisplayName(quote.key())),
          TradingTerminalSessionController.OPTION_SELECT_COMMODITY_PREFIX
              + quote.key().optionToken());
    }
  }

  private void addCommodityActionOptions(OptionPanelAPI options) {
    if (!session.isCommodityDetailActive() || session.commodityCommandInFlight) {
      return;
    }
    if (session.commodityPreview.isPresent()) {
      options.addOption(
          session.productLabel(
              "sxb.ui.commodity.confirm_action", "Confirm commodity action", "确认商品操作"),
          TradingTerminalSessionController.OPTION_COMMODITY_CONFIRM);
      options.addOption(
          session.productLabel(
              "sxb.ui.commodity.cancel_action", "Cancel commodity review", "取消商品复核"),
          TradingTerminalSessionController.OPTION_COMMODITY_CANCEL_DRAFT);
      return;
    }
    options.addOption(
        session.productLabel("sxb.ui.commodity.edit_quantity", "Edit commodity quantity", "编辑商品数量"),
        TradingTerminalSessionController.OPTION_COMMODITY_QUANTITY_EDIT);
    options.addOption(
        session.productLabel("sxb.ui.commodity.preview_open", "Preview LONG open", "预览商品多头开仓"),
        TradingTerminalSessionController.OPTION_COMMODITY_PREVIEW_OPEN);
    if (session.selectedCommodityPosition().isPresent()) {
      options.addOption(
          session.productLabel(
              "sxb.ui.commodity.preview_close", "Preview FIFO close", "预览 FIFO 平仓"),
          TradingTerminalSessionController.OPTION_COMMODITY_PREVIEW_CLOSE);
    }
  }

  private void addTradeOptions(OptionPanelAPI options, Optional<CommittedSnapshotV1> current) {
    options.addOption(
        String.format(
            Locale.ROOT,
            session.label("sxb.ui.order.buy_one", "Buy %d at market"),
            session.tradingSettings.primaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_BUY_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            session.label("sxb.ui.order.buy_ten", "Buy %d at market"),
            session.tradingSettings.secondaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_BUY_TEN);
    options.addOption(
        String.format(
            Locale.ROOT,
            session.label("sxb.ui.order.sell_one", "Sell %d at market"),
            session.tradingSettings.primaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_SELL_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            session.label("sxb.ui.order.sell_ten", "Sell %d at market"),
            session.tradingSettings.secondaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_SELL_TEN);
    options.addOption(
        String.format(
            Locale.ROOT,
            session.label("sxb.ui.order.limit_buy_one", "Buy %d at bid (limit)"),
            session.tradingSettings.primaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_LIMIT_BUY_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            session.label("sxb.ui.order.limit_sell_one", "Sell %d at ask (limit)"),
            session.tradingSettings.primaryOrderQuantity()),
        TradingTerminalSessionController.OPTION_LIMIT_SELL_ONE);
    options.addOption(
        String.format(
            Locale.ROOT,
            session.label("sxb.ui.order.stop_sell_one", "Protect %d units with %s%% stop"),
            session.tradingSettings.primaryOrderQuantity(),
            TradingTerminalSessionController.percent(
                session.tradingSettings.stopTriggerDiscountBps())),
        TradingTerminalSessionController.OPTION_STOP_SELL_ONE);
    options.addOption(
        session.label("sxb.ui.order.custom_market_buy", "Custom market buy"),
        TradingTerminalSessionController.OPTION_CUSTOM_MARKET_BUY);
    options.addOption(
        session.label("sxb.ui.order.custom_market_sell", "Custom market sell"),
        TradingTerminalSessionController.OPTION_CUSTOM_MARKET_SELL);
    options.addOption(
        session.label("sxb.ui.order.custom_limit_buy", "Custom limit buy"),
        TradingTerminalSessionController.OPTION_CUSTOM_LIMIT_BUY);
    options.addOption(
        session.label("sxb.ui.order.custom_limit_sell", "Custom limit sell"),
        TradingTerminalSessionController.OPTION_CUSTOM_LIMIT_SELL);
    options.addOption(
        session.label("sxb.ui.order.custom_stop_sell", "Custom stop price"),
        TradingTerminalSessionController.OPTION_CUSTOM_STOP_SELL);
    options.addOption(
        session.label("sxb.ui.order.toggle_time_in_force", "Order duration")
            + ": "
            + session.orderTimeInForceText(session.orderTimeInForce)
            + " / "
            + session.orderTimeInForceText(
                session.orderTimeInForce == TimeInForce.GTC ? TimeInForce.DAY : TimeInForce.GTC),
        TradingTerminalSessionController.OPTION_TOGGLE_TIME_IN_FORCE);
    OptionalLong sellable = session.sellableQuantity(current);
    if (sellable.isPresent()) {
      options.addOption(
          session.label("sxb.ui.order.sell_all_market", "Sell all at market"),
          TradingTerminalSessionController.OPTION_SELL_ALL_MARKET);
      options.addOption(
          session.label("sxb.ui.order.sell_all_limit", "Sell all at ask (limit)"),
          TradingTerminalSessionController.OPTION_SELL_ALL_LIMIT);
      options.addOption(
          String.format(
              Locale.ROOT,
              session.label("sxb.ui.order.stop_all", "Protect all with %s%% stop"),
              TradingTerminalSessionController.percent(
                  session.tradingSettings.stopTriggerDiscountBps())),
          TradingTerminalSessionController.OPTION_STOP_ALL);
    }
  }

  private void addCancelOptions(OptionPanelAPI options, CommittedSnapshotV1 current) {
    for (OrderReadViewV1 view :
        TradingTerminalSessionController.limited(
            current.activeOrders(), session.displaySettings.visibleOrderLimit())) {
      // 标签刻意保持简短，但 optionData 保留乐观撤单命令所需的完整订单 ID。
      String label =
          session.label("sxb.ui.order.cancel", "Cancel")
              + " "
              + session.sideText(view.order().side())
              + " "
              + session.instrumentDisplayName(view.order().instrumentId())
              + " "
              + view.order().requestedQuantity().units();
      options.addOption(
          label, TradingTerminalSessionController.OPTION_CANCEL_PREFIX + view.order().orderId());
    }
  }

  private String formatMarket(GameMarketObservation market) {
    String industries =
        market.industryNames().isEmpty()
            ? session.label("sxb.ui.readonly.label.no_visible_industries", "No visible industries")
            : joinLimited(
                market.industryNames(), session.displaySettings.industryNamesPerMarketLimit());
    return "  "
        + market.name()
        + " ["
        + market.factionName()
        + "]  "
        + session.label("sxb.ui.readonly.label.size", "Size")
        + " "
        + market.size()
        + "  "
        + industries
        + "  "
        + session.label("sxb.ui.readonly.label.commodities", "Commodities")
        + " "
        + market.economicCommodityCount();
  }

  private static String joinLimited(List<String> values, int maximum) {
    List<String> shown = TradingTerminalSessionController.limited(values, maximum);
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
        if (isSecondaryWorkspace(session.navigation.current())
            && session.navigation.current() != WorkspaceId.COMPANY_RESEARCH) {
          setWorkstationPorthole(session.navigation.current(), readOnlyDataView.portholeBounds());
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
        setWorkstationInspectorPorthole(session.navigation.current(), inspectorPorthole);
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
          .setText(session.positionClosePercentageText());
    }
    if (activeTradingTicketView.hasText("position-close-quantity")) {
      activeTradingTicketView
          .text("position-close-quantity")
          .setText(session.positionCloseQuantityText());
    }
  }

  private final TradingTerminalSessionController session;
}
