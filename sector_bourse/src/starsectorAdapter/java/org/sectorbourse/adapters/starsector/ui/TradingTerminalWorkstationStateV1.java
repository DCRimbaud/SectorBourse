/*
 * 职责：持有交易工作台绘制常量、响应式布局缓存、retained 视图引用与纯 UI 状态。
 * 边界：不计算业务权威结果；通过抽象 session 端口读取 Rust committed 投影。
 * 线程/生命周期：只在战役主线程访问；retained 树与 GL 资源随当前对话框关闭释放。
 * 最近修改：2026-12-24。
 */
package org.sectorbourse.adapters.starsector.ui;

import com.fs.starfarer.api.campaign.BaseCustomUIPanelPlugin;
import com.fs.starfarer.api.campaign.CustomUIPanelPlugin;
import com.fs.starfarer.api.campaign.CustomVisualDialogDelegate;
import com.fs.starfarer.api.campaign.InteractionDialogAPI;
import com.fs.starfarer.api.campaign.InteractionDialogPlugin;
import com.fs.starfarer.api.input.InputEventAPI;
import com.fs.starfarer.api.ui.ButtonAPI;
import com.fs.starfarer.api.ui.CustomPanelAPI;
import com.fs.starfarer.api.ui.LabelAPI;
import com.fs.starfarer.api.ui.PositionAPI;
import com.fs.starfarer.api.ui.TooltipMakerAPI;
import com.fs.starfarer.api.ui.UIComponentAPI;
import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.awt.Color;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import org.lwjgl.input.Keyboard;
import org.lwjgl.input.Mouse;
import org.lwjgl.opengl.GL11;
import org.sectorbourse.adapters.starsector.ui.TradingTerminalSessionStateV1.ChartMode;
import org.sectorbourse.adapters.starsector.ui.framework.Button;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.CompanyResearchViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ContextHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketRailViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.MarketScreenerViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.NumericInputModalV1;
import org.sectorbourse.adapters.starsector.ui.framework.PriceChartViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.ReadOnlyDataViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingNavigationViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingOverlayPanelV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingPanelViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingTicketViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.TradingWorkstationHeaderViewV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiInputEventV1;
import org.sectorbourse.adapters.starsector.ui.framework.UiNode;
import org.sectorbourse.adapters.starsector.ui.framework.UiRect;
import org.sectorbourse.adapters.starsector.ui.framework.UiRoot;
import org.sectorbourse.adapters.starsector.ui.framework.UiTheme;
import org.sectorbourse.adapters.starsector.ui.framework.WatchlistToggleViewV1;
import org.sectorbourse.adapters.starsector.ui.render.StarsectorUiRenderContext;
import org.sectorbourse.bootstrap.runtime.TradingRuntimeSessionV1.CommittedSnapshotV1;
import org.sectorbourse.contracts.risk.StockRiskStatusV1;
import org.sectorbourse.ui.CompanyResearchSectionV1;
import org.sectorbourse.ui.MarketWatchColumnLayoutV1;
import org.sectorbourse.ui.PriceChartBarGeometryV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartVerticalBudgetV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.TradingWorkstationChromeV1;
import org.sectorbourse.ui.TradingWorkstationHeaderLayoutV1;
import org.sectorbourse.ui.TradingWorkstationLayoutV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;
import org.sectorbourse.ui.TradingWorkstationPortholeV1;
import org.sectorbourse.ui.WorkspaceId;

abstract class TradingTerminalWorkstationStateV1
    implements InteractionDialogPlugin, CustomVisualDialogDelegate, CustomUIPanelPlugin {

  static final Color WORKSTATION_HEADER = new Color(TradingWorkstationPaletteV1.HEADER, true);

  static final Color WORKSTATION_NAV = new Color(TradingWorkstationPaletteV1.NAV, true);

  static final Color WORKSTATION_PANEL = new Color(TradingWorkstationPaletteV1.PANEL, true);

  static final Color WORKSTATION_PANEL_ALT =
      new Color(TradingWorkstationPaletteV1.PANEL_ALTERNATE, true);

  static final Color WORKSTATION_CHART = new Color(TradingWorkstationPaletteV1.CHART, true);

  static final Color WORKSTATION_EDGE = new Color(TradingWorkstationPaletteV1.EDGE, true);

  static final Color WORKSTATION_GRID = new Color(TradingWorkstationPaletteV1.GRID, true);

  static final Color WORKSTATION_TEXT = new Color(TradingWorkstationPaletteV1.TEXT, true);

  static final Color WORKSTATION_MUTED = new Color(TradingWorkstationPaletteV1.MUTED_TEXT, true);

  static final Color WORKSTATION_ACCENT = new Color(TradingWorkstationPaletteV1.ACCENT, true);

  static final Color WORKSTATION_INFO = new Color(TradingWorkstationPaletteV1.INFO, true);

  static final Color WORKSTATION_WARM = new Color(0xffb45309, true);

  static final Color TRANSPARENT_CONTROL = new Color(0, 0, 0, 0);

  static final Color WORKSTATION_MA5 = new Color(180, 83, 9);

  static final Color WORKSTATION_MA10 = new Color(37, 99, 235);

  static final Color WORKSTATION_MA20 = new Color(124, 58, 237);

  static final Color WORKSTATION_GLASS_TINT =
      new Color(TradingWorkstationPortholeV1.GLASS_TINT_RGB);
  static final Color WORKSTATION_RIM_TINT =
      new Color(TradingWorkstationChromeV1.GLASS_RIM_TINT_RGB, true);
  static final Color WORKSTATION_RIM_HIGHLIGHT =
      new Color(TradingWorkstationChromeV1.GLASS_RIM_HIGHLIGHT_RGB, true);
  static final Color WORKSTATION_PORTHOLE_EDGE_LIGHT = new Color(0xffdff8fc);
  static final Color[] WORKSTATION_PORTHOLE_BAND_COLORS = {
    new Color(0xffd7dde5), new Color(0xffcdd4dc), new Color(0xffbcc5cf), new Color(0xffaeb7c2)
  };
  static final Color WORKSTATION_PORTHOLE_OUTER = new Color(0xff6b7280);
  static final Color WORKSTATION_PORTHOLE_INNER = new Color(0xff3f4a57);
  static final Color WORKSTATION_PORTHOLE_RIVET = new Color(0xff7b8794);
  static final Color WORKSTATION_PORTHOLE_RIVET_LIGHT = new Color(0xffe8ecf1);

  static final long WORKSTATION_REFRESH_INTERVAL_NANOS = 250_000_000L;

  static final long POINTER_RELEASE_GRACE_NANOS = 500_000_000L;

  static final int[] CANDLE_BATCH_DIRECTIONS = {1, -1, 0};

  static final float MARKET_SPARKLINE_COLUMN_WIDTH = 48f;

  /** 自定义可视对话框提供的原生工作站根面板。 */
  CustomPanelAPI workstationRoot;

  /** 随当前工作站内容重建的子面板。 */
  CustomPanelAPI workstationContent;

  /** 工作站稳定区域；市场刷新只替换数据区域，不替换导航和命令按钮。 */
  Map<WorkstationRegionId, WorkstationRegion> workstationRegions =
      new EnumMap<WorkstationRegionId, WorkstationRegion>(WorkstationRegionId.class);

  /** 固定控件与同根浮层共用的真实 PositionAPI 分层命中路由。 */
  UiPositionHitRouterV1 positionHitRouter = new UiPositionHitRouterV1();

  /** 当前构建阶段正在填充的工作站区域。 */
  WorkstationRegion activeWorkstationRegion;

  /** 市场行按钮只在市场集合或选择变化时重建，价格变化只更新文本。 */
  Map<String, ButtonAPI> workstationMarketButtons = new LinkedHashMap<String, ButtonAPI>();

  /** 自选加减号的共享 retained 覆盖层；视觉和命中不再分别实现。 */
  UiRoot marketWatchToggleUiRoot;

  WatchlistToggleViewV1 marketWatchToggleView;

  boolean marketWatchToggleLayoutDirty;

  /** 交易/行情页自选与股票轨道的共享 retained 行、控制、迷你图和输入 owner。 */
  UiRoot marketRailUiRoot;

  MarketRailViewV1 marketRailView;

  boolean marketRailLayoutDirty;

  int marketRailWidth;

  /** 公司研究左栏的共享搜索/筛选/动态行 retained 视图。 */
  UiRoot companyRailUiRoot;

  CompanyRailViewV1 companyRailView;

  boolean companyRailLayoutDirty;

  int companyRailWidth;

  List<UiNode> companyRailFocusTargets = Collections.emptyList();

  /** 最近一次主动写入按钮的逻辑文本；ButtonAPI.getText 可能返回引擎处理后的展示文本。 */
  Map<String, String> workstationMarketButtonTexts = new LinkedHashMap<String, String>();

  /** 行情名称和涨跌是独立像素列，不能用比例字体空格模拟对齐。 */
  Map<String, LabelAPI> workstationMarketNameLabels = new LinkedHashMap<String, LabelAPI>();

  Map<String, LabelAPI> workstationMarketChangeLabels = new LinkedHashMap<String, LabelAPI>();

  /** 市场表重建时冻结的工具集合；仅结构变化触发重建，tick 价格变化不改变行顺序。 */
  Set<String> workstationMarketUniverse = Collections.emptySet();

  Set<String> workstationPositionUniverse = Collections.emptySet();

  /** 当前市场表格元素用于按同一宽度截断更新的行文本。 */
  TooltipMakerAPI workstationMarketContent;

  /** 关闭自定义可视对话框的回调。 */
  DialogCallbacks workstationCallbacks;

  /** 引擎提供给背景绘制的面板位置。 */
  PositionAPI workstationPosition;

  /** 背景纹理失败只记录一次，避免每帧刷日志。 */
  /** 打开时捕获的工作站逻辑宽度。 */
  float workstationWidth;

  /** 打开时捕获的工作站逻辑高度。 */
  float workstationHeight;

  /** 当前用于绘制和命中的响应式布局。 */
  TradingWorkstationLayoutV1 workstationLayout;

  TradingWorkstationLayoutV1.Bounds workstationInspectorBounds;

  /** 当前区域树对应的导航页面；页面切换才允许重建稳定外壳。 */
  WorkspaceId workstationWorkspace;

  /** 所有生产 retained 根共用同一数据链观察器协议，不建立第二套诊断通道。 */
  UiRoot attachDataChainHealth(UiRoot root) {
    TradingWorkstationDataChainHealthV1.attach(
        root, session().campaignDiagnostics, session().uiRuntimeLog);
    return root;
  }

  WorkspaceId navigationSlideFromWorkspace;

  long navigationSlideStartNanos = Long.MIN_VALUE;

  /** 当前工作区是否应显示左栏行情监控；页面职责决定，而不是所有页面复用同一骨架。 */
  boolean workstationShowMarketWatch;

  /** 当前布局是否实际包含右侧检查器轨道。 */
  boolean workstationShowInspector = true;

  /** 当前页 retained 内容测量出的飞船舷窗洞（工作站局部坐标）；仅对同一工作区生效。 */
  UiRect workstationPortholeBounds = UiRect.EMPTY;

  WorkspaceId workstationPortholeWorkspace;

  /** 右侧票据/侧栏 retained 内容测量出的舷窗洞（工作站局部坐标）。 */
  UiRect workstationInspectorPortholeBounds = UiRect.EMPTY;

  WorkspaceId workstationInspectorPortholeWorkspace;

  /** 左栏 retained 列表测量出的舷窗洞（工作站局部坐标）。 */
  UiRect workstationRailPortholeBounds = UiRect.EMPTY;

  WorkspaceId workstationRailPortholeWorkspace;

  /** 当前鼠标所在区域；只有该区域外壳产生轻微上浮。 */
  WorkstationRegionId hoveredWorkstationRegion;

  /** 当前 hover 区域的共享强调段；仅区域或布局几何引用变化时重建。 */
  WorkstationRegionId hoverAccentRegion;

  TradingWorkstationLayoutV1.Bounds hoverAccentBounds;

  List<TradingWorkstationChromeV1.SegmentV1> hoverAccentSegments = Collections.emptyList();

  /** 顶部 header 内当前 hover 的紧凑段。 */
  TradingWorkstationHeaderLayoutV1.SlotV1 hoveredHeaderSlot =
      TradingWorkstationHeaderLayoutV1.SlotV1.NONE;

  TradingWorkstationHeaderLayoutV1 workstationHeaderLayout;

  TradingWorkstationHeaderViewV1.Navigation workstationHeaderNavigation;

  UiRoot workstationHeaderUiRoot;

  TradingWorkstationHeaderViewV1 workstationHeaderView;

  boolean workstationHeaderLayoutDirty;

  TradingNavigationViewV1 workstationNavigationView;

  UiRoot contextHeaderUiRoot;

  ContextHeaderViewV1 contextHeaderView;

  boolean contextHeaderLayoutDirty;

  int contextHeaderWidth;

  UiRoot companyResearchUiRoot;

  CompanyResearchViewV1 companyResearchView;

  CompanyResearchSectionV1 companySectionSlideFrom;

  long companySectionSlideStartNanos = Long.MIN_VALUE;

  boolean companyResearchLayoutDirty;

  float companyResearchWidth;

  UiRoot marketScreenerUiRoot;

  MarketScreenerViewV1 marketScreenerView;

  boolean marketScreenerLayoutDirty;

  float marketScreenerWidth;

  UiRoot priceChartUiRoot;

  PriceChartViewV1 priceChartView;

  boolean priceChartLayoutDirty;

  int priceChartWidth;

  UiRoot readOnlyDataUiRoot;

  ReadOnlyDataViewV1 readOnlyDataView;

  boolean readOnlyDataLayoutDirty;

  float readOnlyDataWidth;

  UiRoot staleInspectorUiRoot;

  ReadOnlyDataViewV1 staleInspectorView;

  boolean staleInspectorLayoutDirty;

  float staleInspectorWidth;

  UiRoot tradingInspectorUiRoot;

  UiNode tradingInspectorView;

  TradingTicketViewV1 activeTradingTicketView;

  boolean tradingInspectorLayoutDirty;

  float tradingInspectorWidth;

  /** 顶部行业宽度轮播；完整行业集合分页显示，不在布局阶段截成固定四项。 */
  CommittedSnapshotV1 sectorBreadthTickerSnapshot;

  List<String> sectorBreadthTickerPages = Collections.emptyList();

  int sectorBreadthTickerPage;

  long sectorBreadthTickerRotateNanos;

  /** 防止 processInput 与 advance 对同一次关闭重复调用。 */
  boolean workstationClosing;

  /** 首个 UI 渲染生命周期异常只记录一次，避免每帧刷日志或把异常送回引擎主循环。 */
  boolean uiRenderFailureLogged;

  /** 交易与订单页共用底部活动托盘页签。 */
  /** 当前图表可见区域的宿主坐标。 */
  float lastChartDrawX;

  float lastChartDrawBottom;

  float lastChartDrawWidth;

  float lastChartDrawHeight;

  /** 商品图表稳态绘制只保留当前几何、内容与光标的派生快照。 */
  WorkstationChartDrawCacheV1 workstationChartDrawCache = new WorkstationChartDrawCacheV1();

  /** 常驻游标/视口读数标签，避免十字光标移动时重建整个图表区域。 */
  LabelAPI chartReadoutLabel;

  /** 图表底部三个日期锚点；数据身份变化时原地更新文本。 */
  List<LabelAPI> chartAxisLabels = Collections.emptyList();

  /** 图表右侧价格锚点；可见窗口或缩放变化时原地更新文本。 */
  List<LabelAPI> chartPriceAxisLabels = Collections.emptyList();

  /** 标的详情使用的稳定行标签；每 tick 只改文字，不重建 Tooltip 子树。 */
  QuotePanelState quotePanelState;

  /** 当前 MA/MACD/KDJ 的技术指标读数，固定在图表下缘显示。 */
  LabelAPI chartIndicatorLegendLabel;

  /** 覆盖整个工作台的最后添加 Modal 宿主，负责暗幕和输入隔离。 */
  CustomPanelAPI numericInputModalHost;

  /** 仓位退出计划 Modal；只承载真实高级条件订单，不直接成交。 */
  CustomPanelAPI exitPlanModalHost;

  UiRoot exitPlanUiRoot;

  TradingOverlayPanelV1 exitPlanPanelView;

  /** 公司目录人工迁移 Modal；与退出计划共用 retained 覆层和输入所有权。 */
  CustomPanelAPI companyCatalogMigrationModalHost;

  UiRoot companyCatalogMigrationUiRoot;

  /** 键盘数值输入覆层使用独立 retained 根，面板与遮罩由层栈统一绘制和路由。 */
  UiRoot numericInputUiRoot;

  NumericInputModalV1 numericInputView;

  /** 当前工作区导航下划线的左上坐标。 */
  float navigationMarkerX;

  /** 当前工作区导航下划线宽度。 */
  float navigationMarkerWidth;

  /** 最近一次刷新原生数据区域的真实时间；不能使用游戏时间，否则倍速会放大 UI 重建频率。 */
  long lastWorkstationRefreshNanos = System.nanoTime();

  /** 首次观察到主键抬起但捕获仍在时开始计时，给迟到的 LMB_UP 留出交付宽限。 */
  long pointerReleaseGraceStartedNanos = Long.MIN_VALUE;

  /** 最近绘制到工作站的战役时钟值。 */
  long lastWorkstationClockTimestamp = Long.MIN_VALUE;

  /** 本次打开是否已记录原生面板创建成功。 */
  boolean nativeWorkstationReported;

  /** 本次打开是否已记录战役时钟推进。 */
  boolean workstationClockAdvanceReported;

  /** 最近记录的图表点数，避免逐帧写日志。 */
  int lastLoggedChartPointCount = -1;

  /** 最近记录的图表 tick。 */
  long lastLoggedChartTick = Long.MIN_VALUE;

  /** 最近记录的图表标的。 */
  String lastLoggedChartInstrumentId;

  /** 最近驱动数据区域重建的显示指纹；内部历史增长但显示不变时不重建。 */
  String lastWorkstationDataFingerprint;

  /** 与显示指纹配对的不变运行时快照；引用变化即代表权威数据变化。 */
  CommittedSnapshotV1 lastWorkstationDataSnapshot;

  boolean lastWorkstationSnapshotPresent;

  /** 图表在面板内容坐标中的左偏移。 */
  float workstationChartX;

  /** 图表在面板内容坐标中的上偏移。 */
  float workstationChartY;

  /** 图表分配高度。 */
  float workstationChartHeight;

  /** init 后由游戏持有的对话框句柄。 */
  InteractionDialogAPI dialog;

  /** 创建交易终端对话框；依赖、初始快照、只读 provider 和显示设置均在构造时校验。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP2",
      justification = "Campaign-main-thread read bridge; it retains no mutable portfolio state.")
  static final WorkstationChartPaintTargetV1 GL_WORKSTATION_CHART_PAINT_TARGET =
      new GlWorkstationChartPaintTargetV1();

  /** 内容容器只承载子面板，避免根面板和内容层重复触发同一主插件的生命周期。 */
  static final class ContentPanelPlugin extends BaseCustomUIPanelPlugin {
    // 根面板负责渲染和输入；内容容器只承载子面板，不重复接管生命周期。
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

    WorkstationChartPlanV1(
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

    boolean matches(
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

    static WorkstationChartPlanV1 build(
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
              TradingTerminalWorkstationPaintV1.buildWorkstationCandleGeometry(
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
            TradingTerminalWorkstationPaintV1.buildWorkstationMovingAverageGeometry(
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
            TradingTerminalWorkstationPaintV1.buildWorkstationMovingAverageGeometry(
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
            TradingTerminalWorkstationPaintV1.buildWorkstationMovingAverageGeometry(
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
        TradingTerminalWorkstationPaintV1.drawCandleChart(this, target, alphaMult);
      } else if (visibleCandles.size() == 1) {
        // 单个已提交价格点没有横向跨度，绘制水平参考线，避免产生无限 GL 坐标或不可见的零长度线段。
        target.drawChartSinglePriceLine(this, alphaMult);
      } else {
        target.drawChartLineSeries(this, alphaMult);
      }
      if (!flatPriceSpan) {
        TradingTerminalWorkstationPaintV1.drawMovingAverageChart(this, target, alphaMult);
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
    boolean frameResolved;
    float panelX;
    float panelY;
    float panelWidth;
    float panelHeight;
    float chartOffsetX;
    float chartOffsetY;
    float chartAllocatedWidth;
    float chartAllocatedHeight;
    boolean indicatorRequested;
    boolean volumeRequested;
    ChartFrameGeometryV1 frameGeometry;
    WorkstationChartPlanV1 plan;
    WorkstationChartCursorPlanV1 cursor;
    int frameGeometryBuildCount;
    int planBuildCount;
    int cursorBuildCount;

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

    static boolean sameFloat(float left, float right) {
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
  static final class GlWorkstationChartPaintTargetV1 implements WorkstationChartPaintTargetV1 {
    @Override
    public void drawChartGrid(WorkstationChartPlanV1 plan, float alphaMult) {
      GL11.glPushAttrib(GL11.GL_ENABLE_BIT | GL11.GL_CURRENT_BIT | GL11.GL_LINE_BIT);
      GL11.glDisable(GL11.GL_TEXTURE_2D);
      GL11.glEnable(GL11.GL_BLEND);
      GL11.glBlendFunc(GL11.GL_SRC_ALPHA, GL11.GL_ONE_MINUS_SRC_ALPHA);
      GL11.glLineWidth(TradingTerminalWorkstationPaintV1.runtimeLineWidth(1f));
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
      GL11.glLineWidth(TradingTerminalWorkstationPaintV1.runtimeLineWidth(1f));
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
      TradingTerminalWorkstationPaintV1.drawLine(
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
      GL11.glLineWidth(TradingTerminalWorkstationPaintV1.runtimeLineWidth(2f));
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
      GL11.glLineWidth(TradingTerminalWorkstationPaintV1.runtimeLineWidth(1.4f));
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
      TradingTerminalWorkstationPaintV1.drawLine(
          cursorX,
          plan.geometry.chartPlotBottom,
          cursorX,
          plan.geometry.chartTop,
          WORKSTATION_MUTED,
          alphaMult * 0.9f);
      TradingTerminalWorkstationPaintV1.drawLine(
          plan.geometry.absoluteX,
          cursorY,
          plan.geometry.absoluteX + plan.geometry.chartWidth,
          cursorY,
          WORKSTATION_MUTED,
          alphaMult * 0.9f);
    }

    static void drawCandleWicks(WorkstationCandleGeometryV1 geometry, int rgb, float alphaMult) {
      setWorkstationChartRgb(rgb, alphaMult);
      drawChartVertices(geometry.wicks);
    }

    static void drawCandleBodies(WorkstationCandleGeometryV1 geometry, int rgb, float alphaMult) {
      setWorkstationChartRgb(rgb, alphaMult);
      drawChartVertices(geometry.bodies);
    }

    static void drawChartVertices(float[] vertices) {
      for (int offset = 0; offset < vertices.length; offset += 2) {
        GL11.glVertex2f(vertices[offset], vertices[offset + 1]);
      }
    }

    static void setWorkstationChartRgb(int argb, float alpha) {
      GL11.glColor4f(
          ((argb >> 16) & 0xff) / 255f, ((argb >> 8) & 0xff) / 255f, (argb & 0xff) / 255f, alpha);
    }
  }

  /** 交易工作台的稳定区域标识。 */
  enum WorkstationRegionId {
    HEADER,
    MARKET,
    QUOTE,
    CHART,
    TICKET
  }

  /** 一个区域只替换自己的工具提示元素，区域按钮的回调仍由终端统一处理。 */
  static final class WorkstationRegion {

    final WorkstationRegionId id;

    final CustomPanelAPI panel;

    final WorkstationRegionPlugin plugin;

    final float x;

    final float y;

    final float width;

    final List<UIComponentAPI> hosts = new ArrayList<UIComponentAPI>();

    final List<ButtonChromeV1> buttons = new ArrayList<ButtonChromeV1>();

    final List<ListRowChromeV1> listRows = new ArrayList<ListRowChromeV1>();

    WorkstationRegion(
        WorkstationRegionId id,
        CustomPanelAPI panel,
        WorkstationRegionPlugin plugin,
        float x,
        float y,
        float width) {
      this.id = id;
      this.panel = panel;
      this.plugin = plugin;
      this.x = x;
      this.y = y;
      this.width = width;
    }

    void clear() {
      plugin.releaseRetainedDisplayList();
      for (UIComponentAPI host : hosts) {
        panel.removeComponent(host);
      }
      hosts.clear();
      buttons.clear();
      listRows.clear();
    }

    /** 记录真正挂到 CustomPanel 上的 Tooltip 宿主，区域重建时完整释放。 */
    void addHost(UIComponentAPI host) {
      if (host != null) {
        hosts.add(host);
      }
    }

    void addButtonChrome(
        float x, float y, float width, float height, boolean enabled, boolean accent) {
      buttons.add(new ButtonChromeV1(x - this.x, y - this.y, width, height, enabled, accent));
    }

    void addListRowChrome(
        float x, float y, float width, float height, boolean selected, int rowIndex) {
      listRows.add(
          new ListRowChromeV1(
              x - this.x, y - this.y, width, height, selected, Math.max(0, rowIndex)));
    }
  }

  /** 原生 ButtonAPI 只提供填充色；该记录由区域 render 补画可见边界。 */
  static final class ButtonChromeV1 {

    final float x;

    final float y;

    final float width;

    final float height;

    final boolean enabled;

    final boolean accent;

    ButtonChromeV1(float x, float y, float width, float height, boolean enabled, boolean accent) {
      this.x = x;
      this.y = y;
      this.width = Math.max(1f, width);
      this.height = Math.max(1f, height);
      this.enabled = enabled;
      this.accent = accent;
    }
  }

  /** 列表行背景与选区脊线；不参与动作按钮边框绘制。 */
  static final class ListRowChromeV1 {

    final float x;

    final float y;

    final float width;

    final float height;

    final boolean selected;

    final int rowIndex;

    ListRowChromeV1(float x, float y, float width, float height, boolean selected, int rowIndex) {
      this.x = x;
      this.y = y;
      this.width = Math.max(1f, width);
      this.height = Math.max(1f, height);
      this.selected = selected;
      this.rowIndex = rowIndex;
    }
  }

  /** 标的详情稳定 Tooltip 与其单行标签集合。 */
  static final class QuotePanelState {

    final TooltipMakerAPI tooltip;

    final LabelAPI title;

    final LabelAPI name;

    final LabelAPI change;

    final LabelAPI quote;

    final LabelAPI session;

    final LabelAPI position;

    final LabelAPI risk;

    QuotePanelState(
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
  final class WorkstationRegionPlugin extends BaseCustomUIPanelPlugin {

    final WorkstationRegionId id;

    final Color backdropColor;

    final float backdropAlpha;

    PositionAPI position;

    private UiRoot retainedDisplayListRoot;
    private long retainedDisplayListInvalidation;
    private long retainedDisplayListObservedInvalidation;
    private long retainedDisplayListStableSinceNanos;
    private int retainedDisplayListId;
    private float retainedDisplayListX;
    private float retainedDisplayListY;
    private float retainedDisplayListWidth;
    private float retainedDisplayListHeight;
    private float retainedDisplayListViewWidth;
    private float retainedDisplayListAlpha;

    WorkstationRegionPlugin() {
      this(null, null, 0f);
    }

    WorkstationRegionPlugin(WorkstationRegionId id, Color backdropColor, float backdropAlpha) {
      this.id = id;
      this.backdropColor = backdropColor;
      this.backdropAlpha = TradingTerminalWorkstationPaintV1.clamp01(backdropAlpha);
      this.position = null;
    }

    /**
     * 绘制 retained 根；静止画面编译成 OpenGL 显示列表，数据/悬停/布局失效或瞬时动画时重新绘制。
     *
     * <p>这只是绘制命令缓存，不改变 retained 树、数据链观察或命中语义；GPU 不支持显示列表时 会自然退回逐帧直接绘制。
     */
    void paintRetainedRoot(
        UiRoot root, StarsectorUiRenderContext context, UiRect viewport, float alphaMult) {
      Objects.requireNonNull(root, "root");
      Objects.requireNonNull(context, "context");
      long nowNanos = System.nanoTime();
      // 生产宿主此前只读 sequence 而不消费脏区；这里在帧边界排空，避免长局内列表持续增长。
      root.flushInvalidation();
      long invalidation = root.invalidationSequence();
      if (retainedDisplayListRoot != root
          || retainedDisplayListObservedInvalidation != invalidation) {
        releaseRetainedDisplayList();
        retainedDisplayListRoot = root;
        retainedDisplayListObservedInvalidation = invalidation;
        retainedDisplayListStableSinceNanos = nowNanos;
      }
      float alpha = TradingTerminalWorkstationPaintV1.clamp01(alphaMult);
      boolean transientVisual = alpha < 0.999f || root.hasTransientAnimation(nowNanos);
      // 连续悬停/拖动会逐帧失效；等画面稳定一小段时间再编译显示列表，避免反复编译比直接绘制更慢。
      boolean settled =
          retainedDisplayListStableSinceNanos != Long.MIN_VALUE
              && nowNanos - retainedDisplayListStableSinceNanos >= 160_000_000L;
      if (transientVisual || !settled) {
        root.paint(context);
        return;
      }
      float x = position == null ? 0f : position.getX();
      float y = position == null ? 0f : position.getY();
      float width = position == null ? 0f : position.getWidth();
      float height = position == null ? 0f : position.getHeight();
      boolean matches =
          retainedDisplayListId != 0
              && retainedDisplayListRoot == root
              && retainedDisplayListInvalidation == invalidation
              && Float.compare(retainedDisplayListX, x) == 0
              && Float.compare(retainedDisplayListY, y) == 0
              && Float.compare(retainedDisplayListWidth, width) == 0
              && Float.compare(retainedDisplayListHeight, height) == 0
              && Float.compare(retainedDisplayListViewWidth, viewport.width()) == 0
              && Float.compare(retainedDisplayListAlpha, alpha) == 0;
      if (matches && GL11.glIsList(retainedDisplayListId)) {
        GL11.glCallList(retainedDisplayListId);
        return;
      }
      releaseRetainedDisplayList();
      retainedDisplayListRoot = root;
      retainedDisplayListObservedInvalidation = invalidation;
      retainedDisplayListStableSinceNanos = nowNanos;
      int listId = GL11.glGenLists(1);
      if (listId == 0) {
        root.paint(context);
        return;
      }
      boolean compiled = false;
      try {
        GL11.glNewList(listId, GL11.GL_COMPILE);
        try {
          root.paint(context);
          compiled = true;
        } finally {
          GL11.glEndList();
        }
      } finally {
        if (!compiled) {
          try {
            GL11.glDeleteLists(listId, 1);
          } catch (RuntimeException | LinkageError ignored) {
            // 编译异常优先向上传播；无当前 GL 上下文时删除失败不影响后续回退。
          }
        }
      }
      retainedDisplayListRoot = root;
      retainedDisplayListInvalidation = invalidation;
      retainedDisplayListId = listId;
      retainedDisplayListX = x;
      retainedDisplayListY = y;
      retainedDisplayListWidth = width;
      retainedDisplayListHeight = height;
      retainedDisplayListViewWidth = viewport.width();
      retainedDisplayListAlpha = alpha;
    }

    void releaseRetainedDisplayList() {
      int listId = retainedDisplayListId;
      retainedDisplayListId = 0;
      retainedDisplayListRoot = null;
      retainedDisplayListInvalidation = Long.MIN_VALUE;
      retainedDisplayListObservedInvalidation = Long.MIN_VALUE;
      retainedDisplayListStableSinceNanos = Long.MIN_VALUE;
      if (listId == 0) {
        return;
      }
      try {
        GL11.glDeleteLists(listId, 1);
      } catch (RuntimeException | LinkageError ignored) {
        // 无当前 GL 上下文或驱动不支持显示列表时退化为普通绘制，不向输入/清理路径抛错。
      }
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
      float alpha = TradingTerminalWorkstationPaintV1.clamp01(alphaMult);
      if (backdropColor != null) {
        renderBackdrop(alpha);
      }
      renderListRowBackgrounds(alpha);
    }

    void renderBackdrop(float alphaMult) {
      float left = position.getX();
      float top = position.getY() + position.getHeight();
      float effectiveAlpha =
          TradingTerminalWorkstationPaintV1.clamp01(
              backdropAlpha * TradingTerminalWorkstationPaintV1.clamp01(alphaMult));
      TradingTerminalWorkstationPaintV1.drawRoundedScreenShape(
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
    void renderListRowBackgrounds(float alphaMult) {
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
      float alpha = TradingTerminalWorkstationPaintV1.clamp01(alphaMult);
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

    void fillListRow(float left, float top, float right, float bottom, Color color, float alpha) {
      TradingTerminalWorkstationPaintV1.setFillColor(color, alpha);
      GL11.glBegin(GL11.GL_QUADS);
      GL11.glVertex2f(left, bottom);
      GL11.glVertex2f(right, bottom);
      GL11.glVertex2f(right, top);
      GL11.glVertex2f(left, top);
      GL11.glEnd();
    }

    @Override
    public void render(float alphaMult) {
      float alpha = TradingTerminalWorkstationPaintV1.clamp01(alphaMult);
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

    void renderRetainedHeader(float alphaMult) {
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
        paintRetainedRoot(workstationHeaderUiRoot, renderContext, viewport, alphaMult);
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

    void renderRetainedContextHeader(float alphaMult) {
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
        paintRetainedRoot(contextHeaderUiRoot, renderContext, viewport, alphaMult);
      } finally {
        renderContext.popClip();
      }
    }

    void renderRetainedCompanyResearch(float alphaMult) {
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
        paintRetainedRoot(companyResearchUiRoot, renderContext, viewport, alphaMult);
        setWorkstationPorthole(WorkspaceId.COMPANY_RESEARCH, companyResearchView.portholeBounds());
      } finally {
        renderContext.popClip();
      }
    }

    void renderRetainedMarketScreener(float alphaMult) {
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
        paintRetainedRoot(marketScreenerUiRoot, renderContext, viewport, alphaMult);
      } finally {
        renderContext.popClip();
      }
    }

    void renderRetainedReadOnlyData(float alphaMult) {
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
        paintRetainedRoot(readOnlyDataUiRoot, renderContext, viewport, alphaMult);
        if (isSecondaryWorkspace(session().navigation.current())
            && session().navigation.current() != WorkspaceId.COMPANY_RESEARCH) {
          setWorkstationPorthole(session().navigation.current(), readOnlyDataView.portholeBounds());
        }
      } finally {
        renderContext.popClip();
      }
    }

    void renderRetainedPriceChart(float alphaMult) {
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
        paintRetainedRoot(priceChartUiRoot, renderContext, viewport, alphaMult);
      } finally {
        renderContext.popClip();
      }
    }

    void renderRetainedStaleInspector(float alphaMult) {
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
        paintRetainedRoot(staleInspectorUiRoot, renderContext, viewport, alphaMult);
      } finally {
        renderContext.popClip();
      }
    }

    void renderRetainedTradingInspector(float alphaMult) {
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
        paintRetainedRoot(tradingInspectorUiRoot, renderContext, viewport, alphaMult);
        UiRect inspectorPorthole = UiRect.EMPTY;
        if (tradingInspectorView instanceof TradingTicketViewV1) {
          inspectorPorthole = ((TradingTicketViewV1) tradingInspectorView).portholeBounds();
        } else if (tradingInspectorView instanceof TradingPanelViewV1) {
          inspectorPorthole = ((TradingPanelViewV1) tradingInspectorView).portholeBounds();
        }
        setWorkstationInspectorPorthole(session().navigation.current(), inspectorPorthole);
      } finally {
        renderContext.popClip();
      }
    }

    void renderRetainedMarketToggles(float alphaMult) {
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
        paintRetainedRoot(marketWatchToggleUiRoot, renderContext, viewport, alphaMult);
      } finally {
        renderContext.popClip();
      }
    }

    void renderRetainedCompanyRail(float alphaMult) {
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
        paintRetainedRoot(companyRailUiRoot, renderContext, viewport, alphaMult);
        setWorkstationRailPorthole(WorkspaceId.COMPANY_RESEARCH, companyRailView.portholeBounds());
      } finally {
        renderContext.popClip();
      }
    }

    void renderRetainedMarketRail(float alphaMult) {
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
        paintRetainedRoot(marketRailUiRoot, renderContext, viewport, alphaMult);
      } finally {
        renderContext.popClip();
      }
    }

    void renderControlChrome(float alphaMult) {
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
      GL11.glLineWidth(TradingTerminalWorkstationPaintV1.runtimeLineWidth(1f));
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
        TradingTerminalWorkstationPaintV1.setLineColor(
            color, alphaMult * (control.enabled ? 0.88f : 0.52f) * glow);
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
      if (modalOverlayOpen()) {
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

    boolean dispatchRetainedHeaderInput(InputEventAPI event) {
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

    boolean dispatchRetainedCompanyResearchInput(InputEventAPI event) {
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

    void dispatchRetainedViewEvents(UiRoot root, List<InputEventAPI> events) {
      StarsectorUiInputDispatchV1.dispatchAll(root, position, events);
    }

    boolean dispatchRetainedMarketToggleInput(InputEventAPI event) {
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
      TradingTerminalWorkstationStateV1.this.buttonPressed(buttonId);
    }
  }

  static MarketWatchColumnLayoutV1.Layout marketWatchColumnLayout(float rowWidth) {
    return MarketWatchColumnLayoutV1.resolve(Math.max(1f, rowWidth), MARKET_SPARKLINE_COLUMN_WIDTH);
  }

  /** 非交易工作区使用各自的摘要、主内容、专用侧栏和活动区，不复用交易票据栈。 */
  static boolean isSecondaryWorkspace(WorkspaceId workspace) {
    return workspace == WorkspaceId.ORDERS
        || workspace == WorkspaceId.ACCOUNT
        || workspace == WorkspaceId.COMPANY_RESEARCH
        || workspace == WorkspaceId.DIAGNOSTICS;
  }

  Color directionColor(long delta) {
    if (delta == 0L) {
      return Color.LIGHT_GRAY;
    }
    return delta > 0L ? session().directionUp : session().directionDown;
  }

  static Color riskColor(StockRiskStatusV1 status) {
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

  abstract TradingTerminalSessionController session();

  public abstract void buttonPressed(Object buttonId);

  abstract boolean handleChartScroll(InputEventAPI event);

  abstract boolean modalOverlayOpen();

  abstract void setWorkstationPorthole(WorkspaceId workspace, UiRect localBounds);

  abstract void setWorkstationInspectorPorthole(WorkspaceId workspace, UiRect localBounds);

  abstract void setWorkstationRailPorthole(WorkspaceId workspace, UiRect localBounds);

  abstract void drawRoundedLocalOutline(
      Color color,
      float localX,
      float localY,
      float width,
      float height,
      float radius,
      float alpha,
      float strokeWidth);
}
