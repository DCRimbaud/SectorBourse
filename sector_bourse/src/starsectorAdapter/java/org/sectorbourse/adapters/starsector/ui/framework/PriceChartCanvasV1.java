/*
 * 职责：把不可变 PriceChartContentV1 绘制为共享 retained K 线，并处理 hover、拖动、双轴缩放与局部重绘。
 * 输入/输出：内容规格和画面指针/滚轮输出主图、副图、坐标轴、覆盖层、十字光标及视口回调。
 * 不变量：主图/成交量/指标共享同一横向窗口；所有几何受成对裁剪约束；拖动与滚轮不重建工具树；稳态重绘复用唯一当前布局缓存。
 * 边界：不读取游戏对象、运行时或正式存档，不格式化业务单位，不直接调用 GL/Java2D。
 * 失败语义：空蜡烛不编排坐标；非法视口由纯模型校正；指针超出主图时不触发缩放或拖动；缓存只保留当前几何/主题/帧/hover 快照。
 * 已知限制：真实 BMFont 字形、DPI、GL 裁剪和点击手感仍需玩家主动实机确认。
 * 最近修改：2026-12-22。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import org.sectorbourse.ui.PriceChartAxisScaleV1;
import org.sectorbourse.ui.PriceChartBarGeometryV1;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartTechnicalIndicatorsV1;
import org.sectorbourse.ui.PriceChartVerticalBudgetV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 运行时和 Java2D 预览共同消费的 retained K 线画布。 */
public final class PriceChartCanvasV1 extends UiNode {
  /** 右轴同时容纳价格和涨跌幅，英文格式化后必须保留足够的独立列宽。 */
  private static final int AXIS_WIDTH_WIDE = 126;

  private static final int AXIS_WIDTH_COMPACT = 112;
  private static final int PANEL_GAP = 6;
  private static final int TICK_COUNT = 5;
  private static final int AXIS_LABEL_HEIGHT = 14;
  private static final int OVERLAY_LABEL_HEIGHT = 16;
  private static final int OVERLAY_LABEL_GAP = 2;
  private static final int MARKER_OUTER = 20;
  private static final int QUOTE_ROW_Y = 4;
  private static final int QUOTE_ROW_HEIGHT = 24;
  private static final int METRIC_ROW_Y = 30;
  private static final int METRIC_ROW_HEIGHT = 22;
  private static final int READOUT_ROW_Y = 55;
  private static final int READOUT_ROW_HEIGHT = 16;
  private static final int TRADE_CARD_WIDTH = 218;
  private static final int TRADE_CARD_HEIGHT = 86;
  private static final float TRADE_PNL_SHELF_HEIGHT = 28f;
  private static final int TRADE_PNL_TAG_HEIGHT = 16;
  private static final float TRADE_PNL_TAG_GAP = 3f;
  private static final int TRADE_PNL_MIN_WIDTH = 42;

  /** 交易盈亏标签按真实文本宽度测量并保留上限，避免英文信用点后缀被截断。 */
  private static final int TRADE_PNL_MAX_WIDTH = 220;

  private static final String BODY_FONT = "default";
  private static final String UI_FONT = "insignia15LTaa";

  private final PriceChartContentV1 content;
  private PriceChartViewportV1 horizontal;
  private PriceChartPriceViewportV1 vertical;
  private boolean dragging;
  private float dragLastPointerX;
  private int hoveredIndex = -1;
  private float cursorX;
  private float cursorY;
  private long cursorPriceRaw;
  private int hoverPane = -1;
  private PlotLayout plotLayout = PlotLayout.empty();
  private GeometryV1 geometry;
  private PriceChartContentV1.FrameV1 frame;
  private List<UiRect> overlayLabelBounds = Collections.emptyList();
  private List<UiRect> priceAxisLabelBounds = Collections.emptyList();
  private List<UiRect> markerBounds = Collections.emptyList();
  private UiRect latestPriceTagBounds = UiRect.EMPTY;
  private UiRect cursorPriceTagBounds = UiRect.EMPTY;
  private UiRect previousCloseTagBounds = UiRect.EMPTY;
  private List<UiRect> headerMetricBounds = Collections.emptyList();
  private UiRect tradeCardBounds = UiRect.EMPTY;
  private UiRect quoteValueBounds = UiRect.EMPTY;
  private UiRect quoteChangeBounds = UiRect.EMPTY;
  private List<TradePnlTagV1> tradePnlTags = Collections.emptyList();
  private List<UiRect> tradePnlTagBounds = Collections.emptyList();
  private String hoveredTradeFillId;
  private int paintedAxisTickCount;
  private StaticPaintLayoutV1 staticPaintLayout;
  private FramePaintLayoutV1 framePaintLayout;
  private HoverPaintLayoutV1 hoverPaintLayout;
  private StaticPaintLayoutV1 formattedCursorPriceLayout;
  private long formattedCursorPriceRaw = Long.MIN_VALUE;
  private String formattedCursorPriceText = "";
  private StaticPaintLayoutV1 tradeCardCacheLayout;
  private int tradeCardCacheIndex = Integer.MIN_VALUE;
  private int tradeCardCachePane = Integer.MIN_VALUE;
  private String tradeCardCacheFillId;
  private boolean tradeCardCacheInitialized;
  private TradeCardRenderV1 tradeCardCache;
  private int staticPaintLayoutBuildCount;
  private int framePaintLayoutBuildCount;
  private int hoverPaintLayoutBuildCount;

  /** 使用已验证内容建立画布并初始化本地双轴视口。 */
  public PriceChartCanvasV1(PriceChartContentV1 content) {
    super(UiStyle.of());
    this.content = Objects.requireNonNull(content, "content");
    horizontal = content.initialViewport();
    vertical = content.initialPriceViewport();
  }

  public PriceChartViewportV1 viewport() {
    return horizontal;
  }

  public PriceChartPriceViewportV1 priceViewport() {
    return vertical;
  }

  public boolean isDragging() {
    return dragging;
  }

  @Override
  protected void onPointerCaptureCancelled() {
    if (!dragging) {
      return;
    }
    dragging = false;
    content.listener().changed(horizontal, vertical, true);
    invalidate(bounds());
  }

  public int hoveredIndex() {
    return hoveredIndex;
  }

  public long cursorPriceRaw() {
    return cursorPriceRaw;
  }

  /** 返回吸附后的十字光标横坐标。 */
  public float cursorX() {
    return cursorX;
  }

  /** 返回当前光标所在 pane：0 主图、1 成交量、2 指标；无光标时为 -1。 */
  public int hoverPane() {
    return hoverPane;
  }

  /** 返回最近一次绘制时右轴最新价标签的边界。 */
  public UiRect latestPriceTagBounds() {
    return latestPriceTagBounds;
  }

  /** 返回最近一次绘制时右轴光标价标签的边界；无光标时为空矩形。 */
  public UiRect cursorPriceTagBounds() {
    return cursorPriceTagBounds;
  }

  /** 返回右轴昨收参考标签边界。 */
  public UiRect previousCloseTagBounds() {
    return previousCloseTagBounds;
  }

  /** 返回顶部开高低收/量数值块边界。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The canvas owns the immutable painted header metric bounds snapshot.")
  public List<UiRect> headerMetricBounds() {
    return headerMetricBounds;
  }

  /** 返回当前交易悬浮卡边界；未激活时为空矩形。 */
  public UiRect tradeCardBounds() {
    return tradeCardBounds;
  }

  /** 返回顶栏最新价文本框边界。 */
  public UiRect quoteValueBounds() {
    return quoteValueBounds;
  }

  /** 返回顶栏涨跌幅胶囊边界；无百分比时为空矩形。 */
  public UiRect quoteChangeBounds() {
    return quoteChangeBounds;
  }

  /** 返回底部已实现盈亏标签边界。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The canvas owns the immutable painted trade tag bounds snapshot.")
  public List<UiRect> tradePnlTagBounds() {
    return tradePnlTagBounds;
  }

  /** 返回主价格绘图区；未布局时为空矩形。 */
  public UiRect plotBounds() {
    return plotLayout.primary;
  }

  /** 返回成交量副图区；未启用时为空矩形。 */
  public UiRect volumePaneBounds() {
    return plotLayout.volume;
  }

  /** 返回指标副图区；未启用时为空矩形。 */
  public UiRect indicatorPaneBounds() {
    return plotLayout.indicator;
  }

  /** 返回最近一次绘制时右轴刻度的文本边界。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The canvas owns the immutable paint bounds snapshot for tests and hosts.")
  public List<UiRect> priceAxisLabelBounds() {
    return priceAxisLabelBounds;
  }

  /** 返回最近一次绘制时覆盖层标签边界，用于验证彼此不重叠。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The canvas owns the immutable paint bounds snapshot for tests and hosts.")
  public List<UiRect> overlayLabelBounds() {
    return overlayLabelBounds;
  }

  /** 返回最近一次绘制时成交/风险标记边界。 */
  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification = "The canvas owns the immutable paint bounds snapshot for tests and hosts.")
  public List<UiRect> markerBounds() {
    return markerBounds;
  }

  /** 返回当前双轴窗口对应的不可变派生帧。 */
  public PriceChartContentV1.FrameV1 frame() {
    ensureGeometry();
    return frame;
  }

  public int axisTickCount() {
    return paintedAxisTickCount;
  }

  int staticPaintLayoutBuildCountForTests() {
    return staticPaintLayoutBuildCount;
  }

  int framePaintLayoutBuildCountForTests() {
    return framePaintLayoutBuildCount;
  }

  int hoverPaintLayoutBuildCountForTests() {
    return hoverPaintLayoutBuildCount;
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    int width = widthSpec.mode() == MeasureSpec.Mode.EXACTLY ? widthSpec.size() : 640;
    int height = heightSpec.mode() == MeasureSpec.Mode.EXACTLY ? heightSpec.size() : 360;
    return UiSizing.resolve(
        style(), widthSpec, heightSpec, Math.max(1, width), Math.max(1, height));
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    plotLayout = computePlotLayout(assignedBounds);
    geometry = null;
    frame = null;
    staticPaintLayout = null;
    framePaintLayout = null;
    hoverPaintLayout = null;
    formattedCursorPriceLayout = null;
    formattedCursorPriceRaw = Long.MIN_VALUE;
    formattedCursorPriceText = "";
    tradeCardCacheLayout = null;
    tradeCardCacheIndex = Integer.MIN_VALUE;
    tradeCardCachePane = Integer.MIN_VALUE;
    tradeCardCacheFillId = null;
    tradeCardCacheInitialized = false;
    tradeCardCache = null;
    overlayLabelBounds = Collections.emptyList();
    priceAxisLabelBounds = Collections.emptyList();
    markerBounds = Collections.emptyList();
    latestPriceTagBounds = UiRect.EMPTY;
    cursorPriceTagBounds = UiRect.EMPTY;
    previousCloseTagBounds = UiRect.EMPTY;
    headerMetricBounds = Collections.emptyList();
    tradeCardBounds = UiRect.EMPTY;
    quoteValueBounds = UiRect.EMPTY;
    quoteChangeBounds = UiRect.EMPTY;
    tradePnlTags = Collections.emptyList();
    tradePnlTagBounds = Collections.emptyList();
    hoveredTradeFillId = null;
    paintedAxisTickCount = 0;
    if (!plotLayout.primary.isPositive() || paneAt(cursorX, cursorY) < 0) {
      hoveredIndex = -1;
      cursorPriceRaw = 0L;
      hoverPane = -1;
    }
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    if (!bounds().isPositive()) {
      return;
    }
    context.pushClip(bounds());
    try {
      paintInside(context);
    } finally {
      context.popClip();
    }
  }

  @Override
  public boolean handleInput(UiInputEventV1 event) {
    Objects.requireNonNull(event, "event");
    if (content.candles().isEmpty() || !plotLayout.primary.isPositive()) {
      return false;
    }
    if (event.kind() == UiInputEventV1.Kind.WHEEL) {
      return handleWheel(event);
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_DOWN) {
      if (!plotLayout.primary.contains(event.x(), event.y())) {
        return false;
      }
      dragging = true;
      dragLastPointerX = event.x();
      updateHover(event.x(), event.y());
      invalidate(bounds());
      return true;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_MOVE) {
      if (dragging) {
        if (!event.primaryButtonDown()) {
          onPointerCaptureCancelled();
          return true;
        }
        handleDrag(event.x());
        return true;
      }
      boolean changed = updateHover(event.x(), event.y());
      if (changed) {
        invalidate(bounds());
      }
      return paneAt(event.x(), event.y()) >= 0;
    }
    if (event.kind() == UiInputEventV1.Kind.POINTER_UP && dragging) {
      dragging = false;
      updateHover(event.x(), event.y());
      content.listener().changed(horizontal, vertical, true);
      invalidate(bounds());
      return true;
    }
    return false;
  }

  @Override
  protected void onPointerExit() {
    if (dragging) {
      return;
    }
    if (clearHover()) {
      invalidate(bounds());
    }
  }

  private void paintInside(UiRenderContext context) {
    PriceChartContentV1.PaletteV1 palette = content.palette();
    if (!plotLayout.primary.isPositive()) {
      return;
    }
    ensureGeometry();
    StaticPaintLayoutV1 staticLayout = ensureStaticPaintLayout(context);
    FramePaintLayoutV1 currentFrameLayout = ensureFramePaintLayout(context, staticLayout);
    HoverPaintLayoutV1 currentHoverLayout =
        ensureHoverPaintLayout(context, staticLayout, currentFrameLayout);
    GeometryV1 current = geometry;
    paintCanvasChrome(context, palette, staticLayout);
    paintHeader(context, palette, staticLayout, currentFrameLayout);

    context.pushClip(plotLayout.primary);
    try {
      paintPrimaryGrid(context, palette, current);
      paintSeries(context, palette, current, staticLayout);
      paintEventMarkers(context, palette, current);
    } finally {
      context.popClip();
    }
    paintIndicatorsAndVolume(context, palette, current, currentFrameLayout, currentHoverLayout);
    paintCrosshair(context, palette, currentHoverLayout);
    paintPriceAxis(context, palette, staticLayout, currentHoverLayout);
    paintTradePnlShelf(context, palette, staticLayout, currentHoverLayout);
    if (plotLayout.primary.isPositive()) {
      context.pushClip(plotLayout.primary);
      try {
        paintTradeCard(context, palette, currentHoverLayout);
      } finally {
        context.popClip();
      }
    }
    paintAxisAndLegend(context, palette, staticLayout, currentFrameLayout, currentHoverLayout);
  }

  private StaticPaintLayoutV1 ensureStaticPaintLayout(UiRenderContext context) {
    UiTheme theme = context.theme();
    UiRect currentBounds = bounds();
    StaticPaintLayoutV1 cached = staticPaintLayout;
    if (cached != null
        && cached.geometry == geometry
        && cached.content == content
        && cached.theme == theme
        && cached.bounds.equals(currentBounds)) {
      return cached;
    }
    staticPaintLayout = buildStaticPaintLayout(context, geometry, currentBounds);
    staticPaintLayoutBuildCount++;
    framePaintLayout = null;
    hoverPaintLayout = null;
    formattedCursorPriceLayout = null;
    formattedCursorPriceRaw = Long.MIN_VALUE;
    formattedCursorPriceText = "";
    tradeCardCacheLayout = null;
    tradeCardCacheIndex = Integer.MIN_VALUE;
    tradeCardCachePane = Integer.MIN_VALUE;
    tradeCardCacheFillId = null;
    tradeCardCacheInitialized = false;
    tradeCardCache = null;
    overlayLabelBounds = staticPaintLayout.overlayLabelBounds;
    markerBounds = staticPaintLayout.markerBounds;
    tradePnlTags = staticPaintLayout.tradePnlTags;
    tradePnlTagBounds = staticPaintLayout.tradePnlTagBounds;
    return staticPaintLayout;
  }

  private StaticPaintLayoutV1 buildStaticPaintLayout(
      UiRenderContext context, GeometryV1 current, UiRect area) {
    StaticPaintLayoutV1 layout = new StaticPaintLayoutV1(current, content, context.theme(), area);
    PriceChartContentV1.CopyV1 copy = content.copy();
    PriceChartContentV1.PaletteV1 palette = content.palette();
    UiRect primary = current.layout.primary;
    UiRect axis = current.layout.axis;
    layout.quoteRow =
        UiRect.of(
            area.x() + 4f,
            area.y() + QUOTE_ROW_Y,
            Math.max(1f, area.width() - 8f),
            QUOTE_ROW_HEIGHT);
    layout.metricRow =
        UiRect.of(
            layout.quoteRow.x(),
            area.y() + METRIC_ROW_Y,
            layout.quoteRow.width(),
            METRIC_ROW_HEIGHT);
    layout.readoutRow =
        UiRect.of(primary.x(), area.y() + READOUT_ROW_Y, primary.width(), READOUT_ROW_HEIGHT);
    layout.axisStrip =
        UiRect.of(axis.x() + 2f, primary.y(), Math.max(1f, axis.width() - 4f), primary.height());
    layout.separatorRect =
        UiRect.of(Math.max(primary.right(), axis.x() - 5f), primary.y(), 1f, primary.height());
    layout.volumeDivider =
        current.layout.volume.isPositive()
            ? UiRect.of(
                current.layout.volume.x(),
                current.layout.volume.y(),
                current.layout.volume.width(),
                1f)
            : UiRect.EMPTY;
    layout.indicatorDivider =
        current.layout.indicator.isPositive()
            ? UiRect.of(
                current.layout.indicator.x(),
                current.layout.indicator.y(),
                current.layout.indicator.width(),
                1f)
            : UiRect.EMPTY;
    if (current.latestVisible) {
      float dotSize = 5.6f;
      float dotY = clamp(current.latestY - dotSize * 0.5f, primary.y(), primary.bottom() - dotSize);
      layout.latestDotOuter = UiRect.of(primary.right() - dotSize - 1f, dotY, dotSize, dotSize);
      float inner = dotSize * 0.42f;
      layout.latestDotInner =
          UiRect.of(
              layout.latestDotOuter.x() + (dotSize - inner) * 0.5f,
              layout.latestDotOuter.y() + (dotSize - inner) * 0.5f,
              inner,
              inner);
    }
    if (current.geometrySeries.minimumRaw() == current.geometrySeries.maximumRaw()
        && !content.flatHistoryMessage().isEmpty()
        && primary.height() >= 42f) {
      layout.flatHistoryVisible = true;
      layout.flatHistoryText =
          UiSingleLineTextFitV1.fit(
              context,
              content.flatHistoryMessage(),
              BODY_FONT,
              Math.max(1f, primary.width() - 24f));
      layout.flatHistoryRect =
          UiRect.of(primary.x() + 12f, primary.y() + 8f, Math.max(1f, primary.width() - 24f), 16f);
    }

    List<OverlayLabelLayout> overlayLabels = layoutOverlayLabels(context, current);
    List<UiRect> overlayBounds = new ArrayList<UiRect>(overlayLabels.size());
    for (int index = 0; index < overlayLabels.size(); index++) {
      OverlayLabelLayout label = overlayLabels.get(index);
      float x = primary.right() - 4f - label.width;
      label.rect = UiRect.of(x, label.y, label.width, OVERLAY_LABEL_HEIGHT);
      label.textRect =
          UiRect.of(
              label.rect.x() + 6f,
              label.rect.y(),
              Math.max(1f, label.rect.width() - 12f),
              label.rect.height());
      label.connector = Math.abs(label.y + OVERLAY_LABEL_HEIGHT * 0.5f - label.lineY) > 1f;
      overlayBounds.add(label.rect);
    }
    layout.overlayLabels = Collections.unmodifiableList(overlayLabels);
    layout.overlayLabelBounds = Collections.unmodifiableList(overlayBounds);

    List<MarkerLayout> markerLayouts =
        layoutMarkerLayouts(context, current, layout.overlayLabelBounds);
    List<UiRect> markerBoundsList = new ArrayList<UiRect>(markerLayouts.size());
    for (int index = 0; index < markerLayouts.size(); index++) {
      MarkerLayout markerLayout = markerLayouts.get(index);
      markerBoundsList.add(markerLayout.capsule);
    }
    layout.markerLayouts = Collections.unmodifiableList(markerLayouts);
    layout.markerBounds = Collections.unmodifiableList(markerBoundsList);
    List<UiRect> labelObstacles =
        new ArrayList<UiRect>(layout.markerBounds.size() + layout.overlayLabelBounds.size());
    labelObstacles.addAll(layout.markerBounds);
    labelObstacles.addAll(layout.overlayLabelBounds);
    layout.labelObstacles = Collections.unmodifiableList(labelObstacles);
    layout.tradeCandleObstacles = Collections.unmodifiableList(tradeCandleObstacles(current));
    layout.shelf = layoutTradePnlShelf(context, current);
    layout.tradePnlTags = layout.shelf.tags;
    layout.tradePnlTagBounds = layout.shelf.bounds;

    long minimum = current.geometryPriceRange.minimum();
    long maximum = current.geometryPriceRange.maximum();
    long span = Math.max(1L, current.geometryPriceRange.span());
    long referenceRaw = content.candles().get(content.candles().size() - 1).open();
    float tagWidth = Math.max(1f, axis.width() - 6f);
    float tagHeight = 16f;
    float tagMinY = primary.y() + 1f;
    float tagMaxY = Math.max(tagMinY, primary.bottom() - tagHeight - 1f);
    if (current.latestVisible) {
      layout.latestTag =
          placeAlongY(
              axis.x() + 3f,
              current.latestY - tagHeight * 0.5f,
              tagWidth,
              tagHeight,
              tagMinY,
              tagMaxY,
              Collections.<UiRect>emptyList(),
              2f);
    }
    if (layout.latestTag.isPositive()) {
      layout.latestPriceText =
          UiSingleLineTextFitV1.fit(
              context,
              copy.priceLabel(current.latestRaw),
              BODY_FONT,
              Math.max(1f, layout.latestTag.width() - 10f));
      layout.latestPriceTextRect =
          UiRect.of(
              layout.latestTag.x() + 5f,
              layout.latestTag.y(),
              Math.max(1f, layout.latestTag.width() - 10f),
              layout.latestTag.height());
      layout.latestLineY = clamp(current.latestY, primary.y(), primary.bottom());
    }
    if (referenceRaw >= minimum && referenceRaw <= maximum) {
      layout.previousCloseY = valueToY(referenceRaw, primary, minimum, span);
      layout.previousCloseDash =
          Collections.unmodifiableList(
              dashedHorizontal(primary.x(), primary.right(), layout.previousCloseY, 7f, 4f));
    }
    String previousLabel = copy.previousCloseLabel();
    String previousText =
        previousLabel.isEmpty()
            ? copy.priceLabel(referenceRaw)
            : previousLabel + " " + copy.priceLabel(referenceRaw);
    layout.previousCloseText =
        UiSingleLineTextFitV1.fit(context, previousText, BODY_FONT, Math.max(1f, tagWidth - 10f));
    layout.tickSeeds = layoutAxisTickSeeds(context, current, referenceRaw, palette, copy);

    List<PriceChartProjectedSeriesV1.CandleV1> visible = current.geometryVisible;
    if (!visible.isEmpty()) {
      PriceChartProjectedSeriesV1.CandleV1 last = visible.get(visible.size() - 1);
      String latestDate = copy.dateLabel(last.endDayId(), last.endTick());
      layout.latestDateText =
          UiSingleLineTextFitV1.fit(
              context, latestDate, BODY_FONT, Math.max(48f, primary.width() * 0.24f));
      float latestWidth =
          Math.min(
              primary.width() * 0.3f,
              Math.max(48f, context.textWidth(layout.latestDateText, BODY_FONT) + 12f));
      layout.latestDateTag =
          UiRect.of(
              Math.max(primary.x(), primary.right() - latestWidth),
              current.layout.dateAxisY,
              latestWidth,
              16f);
      layout.latestDateTextRect =
          UiRect.of(
              layout.latestDateTag.x() + 5f,
              layout.latestDateTag.y(),
              Math.max(1f, layout.latestDateTag.width() - 10f),
              layout.latestDateTag.height());
      int count = Math.min(5, visible.size());
      float labelWidth = Math.min(92f, Math.max(48f, primary.width() / 5f));
      List<DateLabelRenderV1> dateLabels = new ArrayList<DateLabelRenderV1>(count);
      for (int index = 0; index < count; index++) {
        int candleIndex =
            count == 1 ? 0 : (int) Math.round(index * (visible.size() - 1d) / (count - 1d));
        PriceChartProjectedSeriesV1.CandleV1 candle = visible.get(candleIndex);
        String text =
            UiSingleLineTextFitV1.fit(
                context,
                copy.dateLabel(candle.endDayId(), candle.endTick()),
                BODY_FONT,
                labelWidth);
        float centerX =
            PriceChartBarGeometryV1.centerX(
                primary.x(), primary.width(), visible.size(), candleIndex);
        float labelX =
            clamp(
                centerX - labelWidth * 0.5f,
                primary.x(),
                Math.max(primary.x(), primary.right() - labelWidth));
        dateLabels.add(
            new DateLabelRenderV1(
                text, UiRect.of(labelX, current.layout.dateAxisY, labelWidth, 14f)));
      }
      layout.dateLabels = Collections.unmodifiableList(dateLabels);
    }
    layout.helpText =
        UiSingleLineTextFitV1.fit(
            context, content.helpText(), BODY_FONT, Math.max(1f, area.width()));
    layout.helpRect = UiRect.of(area.x(), current.layout.helpY, area.width(), 14f);
    return layout;
  }

  private List<OverlayLabelLayout> layoutOverlayLabels(
      UiRenderContext context, GeometryV1 current) {
    if (current.overlayLines.isEmpty()) {
      return Collections.emptyList();
    }
    List<OverlayLabelLayout> labels = new ArrayList<OverlayLabelLayout>();
    for (int index = 0; index < current.overlayLines.size(); index++) {
      OverlayLineV1 overlay = current.overlayLines.get(index);
      String text = content.copy().overlayLabel(overlay.kind, overlay.priceRaw, overlay.count);
      if (text == null || text.trim().isEmpty()) {
        continue;
      }
      float availableWidth = Math.max(28f, current.layout.primary.width() - 8f);
      String fitted =
          UiSingleLineTextFitV1.fit(context, text, BODY_FONT, Math.max(20f, availableWidth - 12f));
      float labelWidth =
          Math.min(availableWidth, Math.max(40f, context.textWidth(fitted, BODY_FONT) + 12f));
      float targetY =
          clamp(
              overlay.y - OVERLAY_LABEL_HEIGHT * 0.5f,
              current.layout.primary.y() + 2f,
              current.layout.primary.bottom() - OVERLAY_LABEL_HEIGHT - 2f);
      labels.add(new OverlayLabelLayout(fitted, labelWidth, targetY, overlay.y, overlay.argb));
    }
    labels.sort((left, right) -> Float.compare(left.targetY, right.targetY));
    float minimumY = current.layout.primary.y() + 2f;
    float maximumY = current.layout.primary.bottom() - OVERLAY_LABEL_HEIGHT - 2f;
    float nextY = minimumY;
    for (int index = 0; index < labels.size(); index++) {
      OverlayLabelLayout label = labels.get(index);
      label.y = Math.max(label.targetY, nextY);
      nextY = label.y + OVERLAY_LABEL_HEIGHT + OVERLAY_LABEL_GAP;
    }
    if (!labels.isEmpty() && labels.get(labels.size() - 1).y > maximumY) {
      float shift = labels.get(labels.size() - 1).y - maximumY;
      for (int index = 0; index < labels.size(); index++) {
        labels.get(index).y -= shift;
      }
      for (int index = labels.size() - 2; index >= 0; index--) {
        float ceiling = labels.get(index + 1).y - OVERLAY_LABEL_HEIGHT - OVERLAY_LABEL_GAP;
        if (labels.get(index).y > ceiling) {
          labels.get(index).y = ceiling;
        }
      }
      if (labels.get(0).y < minimumY) {
        float push = minimumY - labels.get(0).y;
        for (int index = 0; index < labels.size(); index++) {
          labels.get(index).y = Math.min(maximumY, labels.get(index).y + push);
        }
      }
    }
    return labels;
  }

  private List<MarkerLayout> layoutMarkerLayouts(
      UiRenderContext context, GeometryV1 current, List<UiRect> overlayBounds) {
    if (current.markers.isEmpty()) {
      return Collections.emptyList();
    }
    UiRect primary = current.layout.primary;
    List<MarkerLayout> layouts = new ArrayList<MarkerLayout>(current.markers.size());
    for (int index = 0; index < current.markers.size(); index++) {
      TradeMarkerV1 marker = current.markers.get(index);
      float width =
          Math.min(48f, Math.max(MARKER_OUTER, context.textWidth(marker.code, UI_FONT) + 12f));
      float height = 16f;
      float x = clamp(marker.x - width * 0.5f, primary.x() + 2f, primary.right() - width - 2f);
      float y = clamp(marker.y - height - 6f, primary.y() + 2f, primary.bottom() - height - 2f);
      layouts.add(new MarkerLayout(marker, x, y, width, height));
    }
    layouts.sort((left, right) -> Float.compare(left.y, right.y));
    List<UiRect> occupied = new ArrayList<UiRect>(overlayBounds);
    float minY = primary.y() + 2f;
    float maxY = Math.max(minY, primary.bottom() - 18f);
    for (int index = 0; index < layouts.size(); index++) {
      MarkerLayout layout = layouts.get(index);
      UiRect placed =
          placeAlongY(
              layout.x, clamp(layout.y, minY, maxY), layout.width, 16f, minY, maxY, occupied, 2f);
      layout.y = placed.y();
      occupied.add(placed);
    }
    for (int index = 0; index < layouts.size(); index++) {
      MarkerLayout layout = layouts.get(index);
      TradeMarkerV1 marker = layout.marker;
      layout.capsule = UiRect.of(layout.x, layout.y, layout.width, layout.height);
      float anchorX = marker.x;
      float anchorY = marker.y;
      layout.edgeX = clamp(anchorX, layout.capsule.x() + 3f, layout.capsule.right() - 3f);
      layout.edgeY = anchorY < layout.capsule.y() ? layout.capsule.y() : layout.capsule.bottom();
      float anchorSize = 5.4f;
      layout.anchorOuter =
          UiRect.of(
              anchorX - anchorSize * 0.5f, anchorY - anchorSize * 0.5f, anchorSize, anchorSize);
      float dotSize = 3.2f;
      layout.anchorInner =
          UiRect.of(anchorX - dotSize * 0.5f, anchorY - dotSize * 0.5f, dotSize, dotSize);
      layout.textRect =
          UiRect.of(
              layout.capsule.x() + 4f,
              layout.capsule.y(),
              Math.max(1f, layout.capsule.width() - 8f),
              layout.capsule.height());
      layout.fittedCode =
          UiSingleLineTextFitV1.fit(
              context, marker.code, UI_FONT, Math.max(1f, layout.textRect.width()));
    }
    return layouts;
  }

  private List<TickSeedV1> layoutAxisTickSeeds(
      UiRenderContext context,
      GeometryV1 current,
      long referenceRaw,
      PriceChartContentV1.PaletteV1 palette,
      PriceChartContentV1.CopyV1 copy) {
    UiRect primary = current.layout.primary;
    UiRect axis = current.layout.axis;
    long minimum = current.geometryPriceRange.minimum();
    long maximum = current.geometryPriceRange.maximum();
    long span = Math.max(1L, current.geometryPriceRange.span());
    List<PriceChartAxisScaleV1.TickV1> scaleTicks =
        PriceChartAxisScaleV1.ticks(minimum, maximum, TICK_COUNT);
    List<TickSeedV1> seeds = new ArrayList<TickSeedV1>(Math.max(2, scaleTicks.size()));
    if (scaleTicks.isEmpty()) {
      addTickSeed(
          seeds, minimum, primary, minimum, span, referenceRaw, axis, palette, copy, context);
      if (maximum > minimum) {
        addTickSeed(
            seeds, maximum, primary, minimum, span, referenceRaw, axis, palette, copy, context);
      }
    } else {
      for (int index = 0; index < scaleTicks.size(); index++) {
        addTickSeed(
            seeds,
            scaleTicks.get(index).priceRaw(),
            primary,
            minimum,
            span,
            referenceRaw,
            axis,
            palette,
            copy,
            context);
      }
    }
    seeds.sort((left, right) -> Float.compare(left.targetY, right.targetY));
    return Collections.unmodifiableList(seeds);
  }

  @SuppressFBWarnings(
      value = "RCN_REDUNDANT_NULLCHECK_OF_NONNULL_VALUE",
      justification = "CopyV1 可返回空串或 null 表示该轴不提供百分比刻度；缓存构建保留空值兜底。")
  private static void addTickSeed(
      List<TickSeedV1> seeds,
      long raw,
      UiRect primary,
      long minimum,
      long span,
      long referenceRaw,
      UiRect axis,
      PriceChartContentV1.PaletteV1 palette,
      PriceChartContentV1.CopyV1 copy,
      UiRenderContext context) {
    int color =
        raw > referenceRaw ? palette.up() : raw < referenceRaw ? palette.down() : palette.muted();
    String text = copy.priceLabel(raw);
    String percent = copy.axisPercentLabel(referenceRaw, raw);
    boolean hasPercent = percent != null && !percent.isEmpty();
    float rectWidth = Math.max(1f, axis.width() - 4f);
    float priceNatural = context.textWidth(context.displayText(text), BODY_FONT);
    float percentNatural =
        hasPercent ? context.textWidth(context.displayText(percent), BODY_FONT) : 0f;
    float percentGap = hasPercent ? 2f : 0f;
    // 优先按自然宽度分配价格与百分比，剩余宽度全部交给涨跌幅，禁止固定 52/48 分栏制造截断。
    float priceWidth =
        hasPercent
            ? Math.max(28f, Math.min(priceNatural, rectWidth - percentNatural - percentGap))
            : rectWidth;
    float percentWidth = hasPercent ? Math.max(1f, rectWidth - priceWidth - percentGap) : 0f;
    seeds.add(
        new TickSeedV1(
            color,
            valueToY(raw, primary, minimum, span),
            hasPercent,
            priceWidth,
            UiSingleLineTextFitV1.fit(context, text, BODY_FONT, priceWidth),
            hasPercent
                ? UiSingleLineTextFitV1.fit(context, percent, BODY_FONT, percentWidth)
                : ""));
  }

  private FramePaintLayoutV1 ensureFramePaintLayout(
      UiRenderContext context, StaticPaintLayoutV1 staticLayout) {
    UiTheme theme = context.theme();
    FramePaintLayoutV1 cached = framePaintLayout;
    if (cached != null
        && cached.staticLayout == staticLayout
        && cached.frame == frame
        && cached.theme == theme) {
      return cached;
    }
    framePaintLayout = buildFramePaintLayout(context, staticLayout, frame);
    framePaintLayoutBuildCount++;
    hoverPaintLayout = null;
    headerMetricBounds = framePaintLayout.header.metricBounds;
    quoteValueBounds = framePaintLayout.header.quoteValueRect;
    quoteChangeBounds =
        framePaintLayout.header.hasChange ? framePaintLayout.header.quoteChangeRect : UiRect.EMPTY;
    return framePaintLayout;
  }

  private FramePaintLayoutV1 buildFramePaintLayout(
      UiRenderContext context,
      StaticPaintLayoutV1 staticLayout,
      PriceChartContentV1.FrameV1 currentFrame) {
    FramePaintLayoutV1 layout = new FramePaintLayoutV1(staticLayout, currentFrame, context.theme());
    PriceChartContentV1.CopyV1 copy = content.copy();
    PriceChartContentV1.PaletteV1 palette = content.palette();
    layout.header = layoutHeader(context, staticLayout, currentFrame, copy, palette);

    List<PriceChartContentV1.LabelPartV1> readoutParts = copy.readoutParts(currentFrame);
    String readoutFallback = readoutParts == null ? copy.readout(currentFrame) : null;
    List<PriceChartContentV1.LabelPartV1> indicatorParts = copy.indicatorLegendParts(currentFrame);
    String indicatorFallback =
        indicatorParts == null || indicatorParts.isEmpty()
            ? copy.indicatorLegend(currentFrame)
            : null;
    List<PriceChartContentV1.LabelPartV1> parts = new ArrayList<PriceChartContentV1.LabelPartV1>();
    parts.add(
        new PriceChartContentV1.LabelPartV1(
            copy.dateLabel(
                    currentFrame.headerCandle().endDayId(), currentFrame.headerCandle().endTick())
                + "  ",
            PriceChartContentV1.ToneV1.MUTED));
    String volumeLabel = copy.volumeLabel();
    if (!volumeLabel.isEmpty()) {
      parts.add(
          new PriceChartContentV1.LabelPartV1(volumeLabel + " ", PriceChartContentV1.ToneV1.MUTED));
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              copy.volumeValueLabel(currentFrame.headerCandle().volumeUnits()),
              PriceChartContentV1.ToneV1.TEXT));
    }
    parts.add(new PriceChartContentV1.LabelPartV1("   ", PriceChartContentV1.ToneV1.MUTED));
    if (readoutParts != null) {
      appendLabelParts(parts, readoutParts);
    } else if (readoutFallback != null) {
      parts.add(
          new PriceChartContentV1.LabelPartV1(readoutFallback, PriceChartContentV1.ToneV1.MUTED));
    }
    if (indicatorParts != null && !indicatorParts.isEmpty()) {
      parts.add(new PriceChartContentV1.LabelPartV1("   ", PriceChartContentV1.ToneV1.MUTED));
      appendLabelParts(parts, indicatorParts);
    } else if (indicatorFallback != null && !indicatorFallback.isEmpty()) {
      parts.add(new PriceChartContentV1.LabelPartV1("   ", PriceChartContentV1.ToneV1.MUTED));
      parts.add(
          new PriceChartContentV1.LabelPartV1(indicatorFallback, PriceChartContentV1.ToneV1.INFO));
    }
    layout.readout =
        layoutTextParts(context, parts, staticLayout.readoutRow, BODY_FONT, palette.muted());

    List<PriceChartContentV1.LabelPartV1> volumeParts = copy.volumeLegendParts(currentFrame);
    String volumeFallback =
        volumeParts == null || volumeParts.isEmpty() ? copy.volumeLegend(currentFrame) : null;
    UiRect volumePane = staticLayout.geometry.layout.volume;
    layout.volumeLegend =
        layoutPaneLegend(
            context, volumePane, volumeParts, volumeFallback, palette.muted(), BODY_FONT);
    layout.indicatorLegend =
        layoutPaneLegend(
            context,
            staticLayout.geometry.layout.indicator,
            indicatorParts,
            indicatorFallback,
            palette.info(),
            BODY_FONT);

    List<PriceChartProjectedSeriesV1.CandleV1> visible = currentFrame.visibleCandles();
    int hovered = currentFrame.hoveredIndex();
    if (hovered >= 0 && hovered < visible.size()) {
      PriceChartProjectedSeriesV1.CandleV1 candle = visible.get(hovered);
      layout.cursorDateText =
          UiSingleLineTextFitV1.fit(
              context,
              copy.dateLabel(candle.endDayId(), candle.endTick()),
              BODY_FONT,
              Math.max(40f, staticLayout.geometry.layout.primary.width() * 0.24f));
      layout.cursorDateWidth =
          Math.min(
              staticLayout.geometry.layout.primary.width() * 0.3f,
              Math.max(48f, context.textWidth(layout.cursorDateText, BODY_FONT) + 12f));
    }
    return layout;
  }

  private HeaderFrameLayoutV1 layoutHeader(
      UiRenderContext context,
      StaticPaintLayoutV1 staticLayout,
      PriceChartContentV1.FrameV1 currentFrame,
      PriceChartContentV1.CopyV1 copy,
      PriceChartContentV1.PaletteV1 palette) {
    HeaderFrameLayoutV1 header = new HeaderFrameLayoutV1();
    UiRect row = staticLayout.quoteRow;
    String latest = copy.priceLabel(currentFrame.headerClose());
    String change = copy.axisPercentLabel(currentFrame.headerOpen(), currentFrame.headerClose());
    float latestWidth = context.textWidth(latest, UI_FONT);
    float changeWidth = change.isEmpty() ? 0f : context.textWidth(change, BODY_FONT);
    float pillWidth = change.isEmpty() ? 0f : changeWidth + 12f;
    float pillX = row.right() - pillWidth;
    float latestRight = pillWidth > 0f ? pillX - 8f : row.right();
    header.latestFitted =
        UiSingleLineTextFitV1.fit(context, latest, UI_FONT, Math.max(1f, latestRight - row.x()));
    float fittedLatestWidth = context.textWidth(header.latestFitted, UI_FONT);
    float latestX = Math.max(row.x(), latestRight - fittedLatestWidth);
    float rightStart = latestX;
    int direction = Long.compare(currentFrame.headerClose(), currentFrame.headerOpen());
    header.directionColor =
        direction > 0 ? palette.up() : direction < 0 ? palette.down() : palette.muted();
    header.quoteValueRect =
        UiRect.of(
            latestX,
            row.y(),
            Math.max(1f, Math.min(latestWidth, latestRight - latestX)),
            row.height());
    if (pillWidth > 0f) {
      header.hasChange = true;
      header.changeText = change;
      header.quoteChangeRect = UiRect.of(pillX, row.y() + 4f, pillWidth, row.height() - 8f);
      header.quoteChangeTextRect =
          UiRect.of(
              header.quoteChangeRect.x() + 6f,
              header.quoteChangeRect.y(),
              Math.max(1f, header.quoteChangeRect.width() - 12f),
              header.quoteChangeRect.height());
    }
    float leftRight = Math.max(row.x(), rightStart - 10f);
    String period = copy.periodLabel();
    float periodWidth =
        period.isEmpty()
            ? 0f
            : Math.min(
                leftRight - row.x(), Math.max(34f, context.textWidth(period, BODY_FONT) + 12f));
    if (periodWidth > 0f) {
      header.hasPeriod = true;
      header.periodPill =
          UiRect.of(leftRight - periodWidth, row.y() + 4f, periodWidth, row.height() - 8f);
      header.periodText =
          UiSingleLineTextFitV1.fit(
              context, period, BODY_FONT, Math.max(1f, header.periodPill.width() - 8f));
      header.periodTextRect =
          UiRect.of(
              header.periodPill.x() + 4f,
              header.periodPill.y(),
              Math.max(1f, header.periodPill.width() - 8f),
              header.periodPill.height());
      leftRight = header.periodPill.x() - 7f;
    }
    String instrument = copy.instrumentName();
    if (!instrument.isEmpty() && leftRight > row.x() + 4f) {
      String fitted =
          UiSingleLineTextFitV1.fit(
              context, instrument, UI_FONT, Math.max(1f, leftRight - row.x()));
      if (!fitted.isEmpty()) {
        header.hasInstrument = true;
        header.instrumentText = fitted;
        header.instrumentRect = UiRect.of(row.x(), row.y(), leftRight - row.x(), row.height());
        header.instrumentColor = copy.instrumentNameColorArgb();
      }
    }

    int metricDirection = Long.compare(currentFrame.headerClose(), currentFrame.headerOpen());
    int metricDirectionColor =
        metricDirection > 0 ? palette.up() : metricDirection < 0 ? palette.down() : palette.text();
    String[] labels = {
      copy.openLabel(), copy.highLabel(), copy.lowLabel(), copy.closeLabel(), copy.volumeLabel()
    };
    String[] values = {
      copy.priceLabel(currentFrame.headerOpen()),
      copy.priceLabel(currentFrame.headerHigh()),
      copy.priceLabel(currentFrame.headerLow()),
      copy.priceLabel(currentFrame.headerClose()),
      copy.volumeValueLabel(currentFrame.headerCandle().volumeUnits())
    };
    int[] valueColors = {
      palette.text(),
      palette.up(),
      palette.down(),
      metricDirectionColor,
      currentFrame.headerCandle().volumeUnits() > 0L ? palette.info() : palette.muted()
    };
    UiRect metricRow = staticLayout.metricRow;
    float gap = 4f;
    float cellWidth = Math.max(1f, (metricRow.width() - gap * (labels.length - 1)) / labels.length);
    List<MetricCellLayoutV1> cells = new ArrayList<MetricCellLayoutV1>(labels.length);
    List<UiRect> metricBounds = new ArrayList<UiRect>(labels.length);
    for (int index = 0; index < labels.length; index++) {
      UiRect cell =
          UiRect.of(
              metricRow.x() + index * (cellWidth + gap),
              metricRow.y(),
              Math.max(1f, cellWidth),
              metricRow.height());
      MetricCellLayoutV1 cellLayout = new MetricCellLayoutV1();
      cellLayout.cell = cell;
      cellLayout.valueColor = valueColors[index];
      String label = labels[index] == null ? "" : labels[index];
      String value = values[index] == null ? "" : values[index];
      if (cell.width() < 62f) {
        cellLayout.compact = true;
        cellLayout.valueRect =
            UiRect.of(cell.x() + 4f, cell.y(), Math.max(1f, cell.width() - 8f), cell.height());
        cellLayout.fittedValue =
            UiSingleLineTextFitV1.fit(context, value, UI_FONT, Math.max(1f, cell.width() - 8f));
      } else {
        // 英文 OHLC 标签比中文单字宽，按实际字宽放宽标签列，再让数值列使用剩余空间。
        float desiredLabelWidth = context.textWidth(context.displayText(label), BODY_FONT);
        float labelWidth = Math.min(44f, Math.max(12f, desiredLabelWidth));
        cellLayout.fittedLabel = UiSingleLineTextFitV1.fit(context, label, BODY_FONT, labelWidth);
        cellLayout.labelRect = UiRect.of(cell.x() + 5f, cell.y(), labelWidth, cell.height());
        float valueX = cell.x() + 5f + labelWidth + 4f;
        float valueWidth = Math.max(1f, cell.right() - 5f - valueX);
        cellLayout.fittedValue = UiSingleLineTextFitV1.fit(context, value, UI_FONT, valueWidth);
        cellLayout.valueRect = UiRect.of(valueX, cell.y(), valueWidth, cell.height());
      }
      cells.add(cellLayout);
      metricBounds.add(cell);
    }
    header.metricCells = Collections.unmodifiableList(cells);
    header.metricBounds = Collections.unmodifiableList(metricBounds);
    return header;
  }

  private static void appendLabelParts(
      List<PriceChartContentV1.LabelPartV1> target, List<PriceChartContentV1.LabelPartV1> source) {
    for (int index = 0; index < source.size(); index++) {
      PriceChartContentV1.LabelPartV1 part = source.get(index);
      if (part != null) {
        target.add(part);
      }
    }
  }

  /** 在缓存构建阶段把分段抬头排成固定文本矩形，稳态重绘只发绘制命令。 */
  private static TextPartsLayoutV1 layoutTextParts(
      UiRenderContext context,
      List<PriceChartContentV1.LabelPartV1> parts,
      UiRect row,
      String fontKey,
      int fallbackColor) {
    if (parts == null || parts.isEmpty() || !row.isPositive()) {
      return TextPartsLayoutV1.empty();
    }
    List<TextPartLayoutV1> laidOut = new ArrayList<TextPartLayoutV1>(parts.size());
    float cursor = row.x();
    boolean drewAny = false;
    for (int index = 0; index < parts.size(); index++) {
      PriceChartContentV1.LabelPartV1 part = parts.get(index);
      if (part == null) {
        continue;
      }
      String text = part.text() == null ? "" : part.text();
      if (text.isEmpty()) {
        continue;
      }
      float remaining = row.right() - cursor;
      if (remaining <= 1f) {
        break;
      }
      String partFont = part.fontKey();
      float width = context.textWidth(text, partFont);
      int color = part.tone() == null ? fallbackColor : part.tone().argb();
      if (width <= remaining) {
        laidOut.add(
            new TextPartLayoutV1(
                text,
                UiRect.of(cursor, row.y(), Math.max(1f, width), row.height()),
                partFont,
                color,
                part.emphasized()));
        cursor += width;
        drewAny = true;
      } else {
        String fitted = UiSingleLineTextFitV1.fit(context, text, partFont, remaining);
        if (!fitted.isEmpty()) {
          laidOut.add(
              new TextPartLayoutV1(
                  fitted,
                  UiRect.of(
                      cursor, row.y(), Math.max(1f, Math.min(remaining, width)), row.height()),
                  partFont,
                  color,
                  part.emphasized()));
          drewAny = true;
        }
        break;
      }
    }
    return new TextPartsLayoutV1(Collections.unmodifiableList(laidOut), drewAny);
  }

  private static PaneLegendLayoutV1 layoutPaneLegend(
      UiRenderContext context,
      UiRect pane,
      List<PriceChartContentV1.LabelPartV1> parts,
      String fallbackText,
      int fallbackColor,
      String fontKey) {
    if (!pane.isPositive()) {
      return PaneLegendLayoutV1.inactive();
    }
    List<PriceChartContentV1.LabelPartV1> resolved = parts;
    if ((resolved == null || resolved.isEmpty())
        && fallbackText != null
        && !fallbackText.isEmpty()) {
      resolved =
          Collections.singletonList(
              new PriceChartContentV1.LabelPartV1(fallbackText, PriceChartContentV1.ToneV1.MUTED));
    }
    if (resolved == null || resolved.isEmpty()) {
      return PaneLegendLayoutV1.inactive();
    }
    float maximumInnerWidth = Math.max(1f, pane.width() - 12f);
    float veilWidth =
        Math.min(
            Math.max(1f, pane.width() - 8f),
            Math.max(28f, partsWidth(context, resolved, fontKey) + 12f));
    UiRect veil = UiRect.of(pane.x() + 4f, pane.y() + 2f, veilWidth, 16f);
    UiRect textRect = UiRect.of(veil.x() + 6f, veil.y(), Math.max(1f, veil.width() - 12f), 16f);
    TextPartsLayoutV1 painted =
        layoutTextParts(context, resolved, textRect, fontKey, fallbackColor);
    String fallback = "";
    UiRect fallbackRect = UiRect.EMPTY;
    if (!painted.drewAny) {
      String fitted = UiSingleLineTextFitV1.fit(context, fallbackText, fontKey, maximumInnerWidth);
      if (fitted != null && !fitted.isEmpty()) {
        fallback = fitted;
        fallbackRect = UiRect.of(textRect.x(), textRect.y(), maximumInnerWidth, textRect.height());
      }
    }
    return new PaneLegendLayoutV1(
        true, veil, painted, !fallback.isEmpty(), fallback, fallbackRect, fallbackColor);
  }

  private ShelfLayoutV1 layoutTradePnlShelf(UiRenderContext context, GeometryV1 current) {
    ShelfLayoutV1 layout = ShelfLayoutV1.empty(current.layout.tradeShelf);
    UiRect shelf = current.layout.tradeShelf;
    if (!shelf.isPositive()) {
      return layout;
    }
    PriceChartContentV1.CopyV1 copy = content.copy();
    List<PriceChartProjectedSeriesV1.CandleV1> visible = current.geometryVisible;
    List<TradePnlTagV1> candidates = new ArrayList<TradePnlTagV1>();
    for (int index = 0; index < content.tradeSummaries().size(); index++) {
      PriceChartTradeSummaryV1.SummaryV1 summary = content.tradeSummaries().get(index);
      int closeIndex = candleIndexForTimestamp(visible, summary.closeDayId(), summary.closeTick());
      if (closeIndex < 0) {
        continue;
      }
      String text = copy.tradePnlLabel(summary.realizedPnlMinorUnits());
      float width =
          clamp(context.textWidth(text, UI_FONT) + 24f, TRADE_PNL_MIN_WIDTH, TRADE_PNL_MAX_WIDTH);
      float anchorX =
          PriceChartBarGeometryV1.centerX(
              current.layout.primary.x(),
              current.layout.primary.width(),
              visible.size(),
              closeIndex);
      float desiredX =
          clamp(
              anchorX - width * 0.5f,
              shelf.x() + 2f,
              Math.max(shelf.x() + 2f, shelf.right() - width - 2f));
      candidates.add(
          new TradePnlTagV1(
              summary,
              closeIndex,
              text,
              summary.realizedPnlMinorUnits(),
              width,
              TRADE_PNL_TAG_HEIGHT,
              desiredX));
    }
    candidates.sort(
        (left, right) -> {
          int xOrder = Float.compare(left.desiredX, right.desiredX);
          if (xOrder != 0) {
            return xOrder;
          }
          if (left.summary == null || right.summary == null) {
            return left.summary == null ? -1 : 1;
          }
          int dayOrder = Long.compare(left.summary.closeDayId(), right.summary.closeDayId());
          if (dayOrder != 0) {
            return dayOrder;
          }
          int tickOrder = Long.compare(left.summary.closeTick(), right.summary.closeTick());
          return tickOrder != 0
              ? tickOrder
              : left.summary.closeFillId().compareTo(right.summary.closeFillId());
        });
    List<TradePnlTagV1> display =
        candidates.isEmpty()
            ? Collections.<TradePnlTagV1>emptyList()
            : fitTradePnlTags(candidates, context, copy, shelf);
    layoutTradePnlTags(display, shelf);
    UiRect axis = current.layout.axis;
    layout.present = true;
    layout.shelf = shelf;
    layout.lane =
        UiRect.of(
            current.layout.primary.x(),
            shelf.y(),
            Math.max(1f, current.layout.primary.width() + axis.width()),
            shelf.height());
    layout.topRule = UiRect.of(layout.lane.x(), layout.lane.y(), layout.lane.width(), 1f);
    layout.bottomRule =
        UiRect.of(layout.lane.x(), layout.lane.bottom() - 1f, layout.lane.width(), 1f);
    layout.axisDivider = UiRect.of(axis.x(), layout.lane.y(), 1f, layout.lane.height());
    String laneLabel = copy.tradeLaneLabel();
    String laneCount = copy.tradeLaneCountLabel(candidates.size());
    float horizontalPadding = 4f;
    float maximumCountWidth = Math.max(1f, axis.width() - horizontalPadding * 2f);
    float countRegionWidth =
        Math.min(maximumCountWidth, Math.max(1f, context.textWidth(laneCount, BODY_FONT)));
    float countRegionX = axis.right() - horizontalPadding - countRegionWidth;
    float labelX = axis.x() + 10f;
    float labelMaximum = Math.max(1f, countRegionX - labelX - 2f);
    String fittedLaneLabel = UiSingleLineTextFitV1.fit(context, laneLabel, BODY_FONT, labelMaximum);
    layout.laneLabelVisible = fittedLaneLabel != null && !fittedLaneLabel.isEmpty();
    if (layout.laneLabelVisible) {
      layout.laneLabel = fittedLaneLabel;
      layout.laneDot =
          UiRect.of(axis.x() + horizontalPadding, shelf.y() + shelf.height() * 0.5f - 2f, 4f, 4f);
      layout.laneLabelRect =
          UiRect.of(
              labelX,
              shelf.y(),
              Math.max(1f, context.textWidth(fittedLaneLabel, BODY_FONT)),
              shelf.height());
    }
    layout.laneCount = UiSingleLineTextFitV1.fit(context, laneCount, BODY_FONT, countRegionWidth);
    layout.laneCountRect = UiRect.of(countRegionX, shelf.y(), countRegionWidth, shelf.height());
    if (display.isEmpty()) {
      UiRect primary = current.layout.primary;
      float emptyWidth = Math.max(1f, primary.width() - 16f);
      String emptyLabel =
          UiSingleLineTextFitV1.fit(context, copy.tradeLaneEmptyLabel(), BODY_FONT, emptyWidth);
      layout.emptyLabelVisible = emptyLabel != null && !emptyLabel.isEmpty();
      if (layout.emptyLabelVisible) {
        layout.emptyLabel = emptyLabel;
        layout.emptyLabelRect = UiRect.of(primary.x() + 8f, shelf.y(), emptyWidth, shelf.height());
      }
    }
    List<UiRect> bounds = new ArrayList<UiRect>(display.size());
    for (int index = 0; index < display.size(); index++) {
      TradePnlTagV1 tag = display.get(index);
      tag.rect = UiRect.of(tag.x, tag.y, tag.width, tag.height);
      tag.accentRect =
          UiRect.of(tag.rect.x() + 2f, tag.rect.y() + 2f, 2f, Math.max(1f, tag.rect.height() - 4f));
      float textWidth = Math.max(1f, tag.rect.width() - 12f);
      tag.textRect = UiRect.of(tag.rect.x() + 7f, tag.rect.y(), textWidth, tag.rect.height());
      tag.fittedText = UiSingleLineTextFitV1.fit(context, tag.text, UI_FONT, textWidth);
      tag.connector = tag.summary != null && tag.candleIndex >= 0;
      if (tag.connector) {
        tag.anchorX =
            PriceChartBarGeometryV1.centerX(
                current.layout.primary.x(),
                current.layout.primary.width(),
                visible.size(),
                tag.candleIndex);
      }
      bounds.add(tag.rect);
    }
    layout.tags = Collections.unmodifiableList(display);
    layout.bounds = Collections.unmodifiableList(bounds);
    return layout;
  }

  private HoverPaintLayoutV1 ensureHoverPaintLayout(
      UiRenderContext context,
      StaticPaintLayoutV1 staticLayout,
      FramePaintLayoutV1 currentFrameLayout) {
    HoverPaintLayoutV1 cached = hoverPaintLayout;
    if (cached != null
        && cached.staticLayout == staticLayout
        && cached.frameLayout == currentFrameLayout
        && cached.frame == frame
        && cached.hoveredIndex == hoveredIndex
        && cached.hoverPane == hoverPane
        && cached.cursorPriceRaw == cursorPriceRaw
        && Float.compare(cached.cursorX, cursorX) == 0
        && Float.compare(cached.cursorY, cursorY) == 0
        && Objects.equals(cached.hoveredTradeFillId, hoveredTradeFillId)) {
      return cached;
    }
    hoverPaintLayout = buildHoverPaintLayout(context, staticLayout, currentFrameLayout);
    hoverPaintLayoutBuildCount++;
    latestPriceTagBounds = hoverPaintLayout.latestPriceTag;
    cursorPriceTagBounds = hoverPaintLayout.cursorPriceTag;
    previousCloseTagBounds = hoverPaintLayout.previousCloseTag;
    priceAxisLabelBounds = hoverPaintLayout.axisLabelBounds;
    paintedAxisTickCount = hoverPaintLayout.tickPlacements.size();
    tradeCardBounds =
        hoverPaintLayout.tradeCard == null ? UiRect.EMPTY : hoverPaintLayout.tradeCard.card;
    return hoverPaintLayout;
  }

  private HoverPaintLayoutV1 buildHoverPaintLayout(
      UiRenderContext context,
      StaticPaintLayoutV1 staticLayout,
      FramePaintLayoutV1 currentFrameLayout) {
    GeometryV1 current = staticLayout.geometry;
    PriceChartContentV1.FrameV1 currentFrame = currentFrameLayout.frame;
    UiRect primary = current.layout.primary;
    UiRect axis = current.layout.axis;
    long minimum = current.geometryPriceRange.minimum();
    long maximum = current.geometryPriceRange.maximum();
    long span = Math.max(1L, current.geometryPriceRange.span());
    long referenceRaw = content.candles().get(content.candles().size() - 1).open();
    float tagWidth = Math.max(1f, axis.width() - 6f);
    float tagHeight = 16f;
    float tagMinY = primary.y() + 1f;
    float tagMaxY = Math.max(tagMinY, primary.bottom() - tagHeight - 1f);
    List<UiRect> tagObstacles = new ArrayList<UiRect>(3);
    UiRect latestTag = staticLayout.latestTag;
    if (latestTag.isPositive()) {
      tagObstacles.add(latestTag);
    }

    UiRect cursorTag = UiRect.EMPTY;
    String cursorPriceText = "";
    UiRect cursorPriceTextRect = UiRect.EMPTY;
    float cursorLineY = 0f;
    if (currentFrame.cursorActive() && hoverPane == 0 && cursorPriceRaw > 0L) {
      cursorLineY = clamp(cursorY, primary.y(), primary.bottom());
      cursorTag =
          placeAlongY(
              axis.x() + 3f,
              cursorY - tagHeight * 0.5f,
              tagWidth,
              tagHeight,
              tagMinY,
              tagMaxY,
              tagObstacles,
              2f);
      if (cursorTag.isPositive()) {
        tagObstacles.add(cursorTag);
        cursorPriceText = cursorPriceText(context, staticLayout, tagWidth);
        cursorPriceTextRect =
            UiRect.of(cursorTag.x() + 5f, cursorTag.y(), Math.max(1f, tagWidth - 10f), tagHeight);
      }
    }

    UiRect previousTag = UiRect.EMPTY;
    UiRect previousTextRect = UiRect.EMPTY;
    if (referenceRaw >= minimum && referenceRaw <= maximum) {
      float previousCloseY = valueToY(referenceRaw, primary, minimum, span);
      previousTag =
          placeAlongY(
              axis.x() + 3f,
              previousCloseY - tagHeight * 0.5f,
              tagWidth,
              tagHeight,
              tagMinY,
              tagMaxY,
              tagObstacles,
              2f);
      if (previousTag.isPositive()) {
        tagObstacles.add(previousTag);
        previousTextRect =
            UiRect.of(
                previousTag.x() + 5f, previousTag.y(), Math.max(1f, tagWidth - 10f), tagHeight);
      }
    }

    float tickWidth = Math.max(1f, axis.width() - 4f);
    float tickMinY = primary.y();
    float tickMaxY = Math.max(tickMinY, primary.bottom() - AXIS_LABEL_HEIGHT);
    List<UiRect> tickObstacles = new ArrayList<UiRect>(tagObstacles);
    List<TickPlacementV1> tickPlacements =
        new ArrayList<TickPlacementV1>(staticLayout.tickSeeds.size());
    List<UiRect> axisBounds = new ArrayList<UiRect>(staticLayout.tickSeeds.size());
    for (int index = 0; index < staticLayout.tickSeeds.size(); index++) {
      TickSeedV1 seed = staticLayout.tickSeeds.get(index);
      UiRect placed =
          placeAlongY(
              axis.x() + 2f,
              seed.targetY - AXIS_LABEL_HEIGHT * 0.5f,
              tickWidth,
              AXIS_LABEL_HEIGHT,
              tickMinY,
              tickMaxY,
              tickObstacles,
              1f);
      tickObstacles.add(placed);
      UiRect priceRect = UiRect.of(placed.x(), placed.y(), seed.priceWidth, AXIS_LABEL_HEIGHT);
      UiRect percentRect = UiRect.EMPTY;
      if (seed.hasPercent) {
        float percentX = placed.x() + seed.priceWidth + 2f;
        percentRect =
            UiRect.of(
                percentX, placed.y(), Math.max(1f, placed.right() - percentX), AXIS_LABEL_HEIGHT);
      }
      tickPlacements.add(new TickPlacementV1(seed, priceRect, percentRect));
      axisBounds.add(placed);
    }

    boolean crosshairActive = currentFrame.cursorActive() && hoveredIndex >= 0;
    List<UiRenderContext.LineSegment> vertical = Collections.emptyList();
    List<UiRenderContext.LineSegment> horizontal = Collections.emptyList();
    if (crosshairActive) {
      float bottom = primary.bottom();
      if (current.layout.volume.isPositive()) {
        bottom = Math.max(bottom, current.layout.volume.bottom());
      }
      if (current.layout.indicator.isPositive()) {
        bottom = Math.max(bottom, current.layout.indicator.bottom());
      }
      bottom = Math.max(bottom, current.layout.dateAxisY + 15f);
      bottom = Math.min(bounds().bottom(), bottom);
      final float dash = 4.5f;
      final float gap = 3.5f;
      List<UiRenderContext.LineSegment> verticalList = new ArrayList<UiRenderContext.LineSegment>();
      for (float y = primary.y(); y < bottom; y += dash + gap) {
        verticalList.add(
            new UiRenderContext.LineSegment(cursorX, y, cursorX, Math.min(bottom, y + dash)));
      }
      vertical = Collections.unmodifiableList(verticalList);
      UiRect paned =
          hoverPane == 3 && current.layout.tradeShelf.isPositive()
              ? current.layout.tradeShelf
              : hoverPane == 2 && current.layout.indicator.isPositive()
                  ? current.layout.indicator
                  : hoverPane == 1 && current.layout.volume.isPositive()
                      ? current.layout.volume
                      : primary;
      float lineY = clamp(cursorY, paned.y(), paned.bottom());
      List<UiRenderContext.LineSegment> horizontalList =
          new ArrayList<UiRenderContext.LineSegment>();
      for (float x = paned.x(); x < paned.right(); x += dash + gap) {
        horizontalList.add(
            new UiRenderContext.LineSegment(x, lineY, Math.min(paned.right(), x + dash), lineY));
      }
      horizontal = Collections.unmodifiableList(horizontalList);
    }

    UiRect volumeHighlight = UiRect.EMPTY;
    if (hoveredIndex >= 0 && hoveredIndex < current.volumeBars.size()) {
      UiRect bar = current.volumeBars.get(hoveredIndex);
      if (bar.isPositive()) {
        volumeHighlight =
            UiRect.of(bar.x() - 2f, bar.y() - 1f, bar.width() + 4f, bar.height() + 1f);
      }
    }

    UiRect cursorDateTag = UiRect.EMPTY;
    UiRect cursorDateTextRect = UiRect.EMPTY;
    if (currentFrameLayout.cursorDateWidth > 0f) {
      float width = currentFrameLayout.cursorDateWidth;
      float x = clamp(cursorX - width * 0.5f, primary.x(), primary.right() - width);
      UiRect tentative = UiRect.of(x, current.layout.dateAxisY, width, 16f);
      if (overlapsWithGap(tentative, staticLayout.latestDateTag, 2f)) {
        x = staticLayout.latestDateTag.x() - width - 4f;
      }
      cursorDateTag =
          UiRect.of(
              Math.max(primary.x(), Math.min(x, primary.right() - width)),
              current.layout.dateAxisY,
              width,
              16f);
      cursorDateTextRect =
          UiRect.of(
              cursorDateTag.x() + 5f,
              cursorDateTag.y(),
              Math.max(1f, cursorDateTag.width() - 10f),
              cursorDateTag.height());
    }

    TradeCardRenderV1 tradeCard = cachedTradeCardRender(context, staticLayout, currentFrameLayout);
    return new HoverPaintLayoutV1(
        staticLayout,
        currentFrameLayout,
        currentFrame,
        hoveredIndex,
        hoverPane,
        cursorPriceRaw,
        cursorX,
        cursorY,
        hoveredTradeFillId,
        latestTag,
        cursorTag,
        cursorPriceText,
        cursorPriceTextRect,
        cursorLineY,
        previousTag,
        previousTextRect,
        Collections.unmodifiableList(tickPlacements),
        Collections.unmodifiableList(axisBounds),
        crosshairActive,
        vertical,
        horizontal,
        volumeHighlight,
        cursorDateTag,
        cursorDateTextRect,
        tradeCard);
  }

  private TradeCardRenderV1 buildTradeCardRender(
      UiRenderContext context,
      StaticPaintLayoutV1 staticLayout,
      FramePaintLayoutV1 currentFrameLayout) {
    GeometryV1 current = staticLayout.geometry;
    PriceChartContentV1.FrameV1 currentFrame = currentFrameLayout.frame;
    if (!currentFrame.cursorActive()
        || hoverPane != 0 && hoverPane != 3
        || hoveredIndex < 0
        || content.tradeSummaries().isEmpty()) {
      return null;
    }
    UiRect primary = current.layout.primary;
    if (primary.width() < 220f || primary.height() < TRADE_CARD_HEIGHT + 12f) {
      return null;
    }
    PriceChartTradeSummaryV1.SummaryV1 summary =
        tradeSummaryForHover(currentFrame.visibleCandles());
    if (summary == null) {
      return null;
    }
    long minimum = current.geometryPriceRange.minimum();
    long span = Math.max(1L, current.geometryPriceRange.span());
    float cardWidth = Math.min(TRADE_CARD_WIDTH, Math.max(180f, primary.width() - 12f));
    float closeX =
        PriceChartBarGeometryV1.centerX(
            primary.x(), primary.width(), currentFrame.visibleCandles().size(), hoveredIndex);
    float closeY =
        clamp(
            valueToY(summary.closePriceRaw(), primary, minimum, span),
            primary.y(),
            primary.bottom());
    UiRect card =
        chooseTradeCardBounds(
            primary,
            cardWidth,
            TRADE_CARD_HEIGHT,
            closeX,
            closeY,
            staticLayout.tradeCandleObstacles,
            staticLayout.labelObstacles);
    if (!card.isPositive()) {
      return null;
    }
    float[] edge = nearestCardEdge(card, closeX, closeY);
    List<UiRenderContext.LineSegment> guide =
        Collections.unmodifiableList(dashedSegment(edge[0], edge[1], closeX, closeY, 5f, 3f));
    PriceChartContentV1.CopyV1 copy = content.copy();
    PriceChartContentV1.PaletteV1 palette = content.palette();
    long realizedPnl = summary.realizedPnlMinorUnits();
    int pnlColor =
        realizedPnl > 0L ? palette.up() : realizedPnl < 0L ? palette.down() : palette.muted();
    float left = card.x() + 10f;
    float right = card.right() - 10f;
    float innerWidth = Math.max(1f, right - left);
    CardLabeledValueLayoutV1 pnlValue =
        layoutCardLabeledValue(
            context,
            copy.tradeProfitLabel(),
            copy.tradePnlLabel(realizedPnl),
            card.x() + 10f,
            card.y() + 7f,
            innerWidth,
            18f,
            pnlColor,
            UI_FONT,
            true);
    long costMinorUnits = summary.costMinorUnits().orElse(0L);
    String returnValue = copy.tradeReturnLabel(realizedPnl, costMinorUnits);
    boolean hasReturn = !returnValue.isEmpty();
    float returnWidth = hasReturn ? Math.min(86f, context.textWidth(returnValue, BODY_FONT)) : 0f;
    String returnText =
        hasReturn ? UiSingleLineTextFitV1.fit(context, returnValue, BODY_FONT, returnWidth) : "";
    UiRect returnTextRect =
        hasReturn ? UiRect.of(right - returnWidth, card.y() + 7f, returnWidth, 18f) : UiRect.EMPTY;
    CardLabeledValueLayoutV1 holdingValue =
        layoutCardLabeledValue(
            context,
            copy.tradeHoldingLabel(),
            copy.tradeQuantityLabel(summary.quantityUnits()),
            card.x() + 10f,
            card.y() + 26f,
            innerWidth,
            16f,
            palette.text(),
            BODY_FONT,
            false);
    UiRect divider = UiRect.of(left, card.y() + 44f, innerWidth, 1f);
    String prices =
        copy.priceLabel(summary.openPriceRaw())
            + "  ->  "
            + copy.priceLabel(summary.closePriceRaw());
    String pricesText = UiSingleLineTextFitV1.fit(context, prices, UI_FONT, innerWidth);
    UiRect pricesRect = UiRect.of(left, card.y() + 48f, innerWidth, 16f);
    String dates =
        copy.dateLabel(summary.openDayId(), summary.openTick())
            + "  -  "
            + copy.dateLabel(summary.closeDayId(), summary.closeTick());
    String datesText = UiSingleLineTextFitV1.fit(context, dates, BODY_FONT, innerWidth);
    UiRect datesRect = UiRect.of(left, card.y() + 66f, innerWidth, 14f);
    return new TradeCardRenderV1(
        card,
        guide,
        UiRect.of(closeX - 3.5f, closeY - 3.5f, 7f, 7f),
        UiRect.of(closeX - 1.6f, closeY - 1.6f, 3.2f, 3.2f),
        pnlValue,
        hasReturn,
        returnText,
        returnTextRect,
        holdingValue,
        divider,
        pricesText,
        pricesRect,
        datesText,
        datesRect);
  }

  private String cursorPriceText(
      UiRenderContext context, StaticPaintLayoutV1 staticLayout, float tagWidth) {
    if (formattedCursorPriceLayout != staticLayout || formattedCursorPriceRaw != cursorPriceRaw) {
      formattedCursorPriceLayout = staticLayout;
      formattedCursorPriceRaw = cursorPriceRaw;
      formattedCursorPriceText =
          UiSingleLineTextFitV1.fit(
              context,
              content.copy().priceLabel(cursorPriceRaw),
              BODY_FONT,
              Math.max(1f, tagWidth - 10f));
    }
    return formattedCursorPriceText;
  }

  private TradeCardRenderV1 cachedTradeCardRender(
      UiRenderContext context,
      StaticPaintLayoutV1 staticLayout,
      FramePaintLayoutV1 currentFrameLayout) {
    if (tradeCardCacheInitialized
        && tradeCardCacheLayout == staticLayout
        && tradeCardCacheIndex == hoveredIndex
        && tradeCardCachePane == hoverPane
        && Objects.equals(tradeCardCacheFillId, hoveredTradeFillId)) {
      return tradeCardCache;
    }
    tradeCardCacheLayout = staticLayout;
    tradeCardCacheIndex = hoveredIndex;
    tradeCardCachePane = hoverPane;
    tradeCardCacheFillId = hoveredTradeFillId;
    tradeCardCacheInitialized = true;
    tradeCardCache = buildTradeCardRender(context, staticLayout, currentFrameLayout);
    return tradeCardCache;
  }

  private static CardLabeledValueLayoutV1 layoutCardLabeledValue(
      UiRenderContext context,
      String label,
      String value,
      float x,
      float y,
      float width,
      float height,
      int valueColor,
      String valueFont,
      boolean bold) {
    String safeLabel = label == null ? "" : label;
    String safeValue = value == null ? "" : value;
    float labelWidth = Math.min(46f, Math.max(18f, context.textWidth(safeLabel, BODY_FONT) + 4f));
    String labelText = UiSingleLineTextFitV1.fit(context, safeLabel, BODY_FONT, labelWidth);
    UiRect labelRect = UiRect.of(x, y, labelWidth, height);
    float valueX = x + labelWidth + 4f;
    float valueWidth = Math.max(1f, x + width - valueX);
    UiRect valueRect = UiRect.of(valueX, y, valueWidth, height);
    String valueText = UiSingleLineTextFitV1.fit(context, safeValue, valueFont, valueWidth);
    UiRect emphasizedRect =
        bold
            ? UiRect.of(valueRect.x() + 0.55f, valueRect.y(), valueRect.width(), valueRect.height())
            : UiRect.EMPTY;
    return new CardLabeledValueLayoutV1(
        labelText, labelRect, valueText, valueRect, valueColor, valueFont, bold, emphasizedRect);
  }

  private void paintHeader(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      StaticPaintLayoutV1 staticLayout,
      FramePaintLayoutV1 frameLayout) {
    paintQuoteRow(context, frameLayout);
    paintMetricBlocks(context, frameLayout);
    paintTextParts(context, frameLayout.readout);
    if (staticLayout.flatHistoryVisible) {
      context.drawText(
          staticLayout.flatHistoryText,
          staticLayout.flatHistoryRect,
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.LEFT);
    }
  }

  private void paintQuoteRow(UiRenderContext context, FramePaintLayoutV1 frameLayout) {
    HeaderFrameLayoutV1 header = frameLayout.header;
    PriceChartContentV1.PaletteV1 palette = content.palette();
    UiTheme.Colors colors = context.theme().colors();
    context.drawText(
        header.latestFitted,
        header.quoteValueRect,
        UI_FONT,
        header.directionColor,
        1f,
        UiTextAlignment.RIGHT);
    if (header.hasChange) {
      int changeSurface =
          TradingWorkstationPaletteV1.mixRgb(colors.surface(), header.directionColor, 0.14f);
      // 涨跌幅小签先把 14% 方向色与卡片表面合成不透明面层，再用三层压缩装甲边包住；
      // 文字也按同一 changeSurface 复算，避免浅色主题下细字落在半透明方向上对比不足。
      UiRoundedGlassPaintV1.fillPanel(
          context, header.quoteChangeRect, changeSurface, 1f, 6f, header.directionColor, 0.42f);
      context.drawText(
          header.changeText,
          header.quoteChangeTextRect,
          BODY_FONT,
          colors.readableText(header.directionColor, changeSurface),
          1f,
          UiTextAlignment.CENTER);
    }
    if (header.hasPeriod) {
      // 周期选择签是固定表头组件，Rail 面层外保留冷青结构边，与下方按钮的实体轮廓一致。
      UiRoundedGlassPaintV1.fillPanel(
          context, header.periodPill, colors.rail(), 1f, 6f, colors.border(), 0.10f);
      context.drawText(
          header.periodText,
          header.periodTextRect,
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.CENTER);
    }
    if (header.hasInstrument) {
      context.drawText(
          header.instrumentText,
          header.instrumentRect,
          UI_FONT,
          colors.readableText(
              header.instrumentColor != 0 ? header.instrumentColor : colors.text(),
              colors.surface()),
          1f,
          UiTextAlignment.LEFT);
    }
    quoteValueBounds = header.quoteValueRect;
    quoteChangeBounds = header.hasChange ? header.quoteChangeRect : UiRect.EMPTY;
  }

  private void paintMetricBlocks(UiRenderContext context, FramePaintLayoutV1 frameLayout) {
    PriceChartContentV1.PaletteV1 palette = content.palette();
    UiTheme.Colors colors = context.theme().colors();
    List<MetricCellLayoutV1> cells = frameLayout.header.metricCells;
    for (int index = 0; index < cells.size(); index++) {
      MetricCellLayoutV1 cellLayout = cells.get(index);
      UiRect cell = cellLayout.cell;
      int cellSurface =
          TradingWorkstationPaletteV1.mixRgb(colors.surface(), colors.surfaceAlternate(), 0.74f);
      // 头部指标格既要读得清又不能像贴纸：先把原 82% 浅底预合成到 cellSurface，
      // 三层实体边使用同一个不透明面层，下面的文字对比度无需猜测透明叠加结果。
      UiRoundedGlassPaintV1.fillPanel(context, cell, cellSurface, 1f, 5f, colors.border(), 0.18f);
      context.pushClip(cell);
      try {
        if (cellLayout.compact) {
          context.drawText(
              cellLayout.fittedValue,
              cellLayout.valueRect,
              UI_FONT,
              colors.readableText(cellLayout.valueColor, cellSurface),
              1f,
              UiTextAlignment.CENTER);
          continue;
        }
        context.drawText(
            cellLayout.fittedLabel,
            cellLayout.labelRect,
            BODY_FONT,
            colors.readableText(palette.muted(), cellSurface),
            0.90f,
            UiTextAlignment.LEFT);
        context.drawText(
            cellLayout.fittedValue,
            cellLayout.valueRect,
            UI_FONT,
            colors.readableText(cellLayout.valueColor, cellSurface),
            1f,
            UiTextAlignment.RIGHT);
      } finally {
        context.popClip();
      }
    }
    headerMetricBounds = frameLayout.header.metricBounds;
  }

  private static float partsWidth(
      UiRenderContext context, List<PriceChartContentV1.LabelPartV1> parts, String fontKey) {
    float width = 0f;
    for (PriceChartContentV1.LabelPartV1 part : parts) {
      if (part != null && part.text() != null && !part.text().isEmpty()) {
        String partFont = part.fontKey() == null ? fontKey : part.fontKey();
        width += context.textWidth(part.text(), partFont);
      }
    }
    return width;
  }

  private static void paintTextParts(UiRenderContext context, TextPartsLayoutV1 layout) {
    UiTheme.Colors colors = context.theme().colors();
    for (int index = 0; index < layout.parts.size(); index++) {
      TextPartLayoutV1 part = layout.parts.get(index);
      int color = colors.readableText(part.color, colors.surface());
      context.drawText(part.text, part.bounds, part.fontKey, color, 1f, UiTextAlignment.LEFT);
      if (part.emphasized) {
        context.drawText(
            part.text, part.emphasizedBounds, part.fontKey, color, 1f, UiTextAlignment.LEFT);
      }
    }
  }

  private void paintCanvasChrome(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      StaticPaintLayoutV1 staticLayout) {
    // 坐标轴承载刻度与最新价标记，是图表内部固定组件；Rail 面层用三层实体边收口，
    // 内部网格与分隔线仍绘制在最上层，数据含义保持不变。
    UiRoundedGlassPaintV1.fillPanel(
        context,
        staticLayout.axisStrip,
        context.theme().colors().rail(),
        1f,
        6f,
        palette.grid(),
        0.22f);
    context.fill(staticLayout.separatorRect, palette.grid(), 0.24f);
    if (staticLayout.volumeDivider.isPositive()) {
      context.fill(staticLayout.volumeDivider, palette.grid(), 0.90f);
    }
    if (staticLayout.indicatorDivider.isPositive()) {
      context.fill(staticLayout.indicatorDivider, palette.grid(), 0.90f);
    }
  }

  private void paintPrimaryGrid(
      UiRenderContext context, PriceChartContentV1.PaletteV1 palette, GeometryV1 current) {
    context.fillBatch(current.gridRects, palette.grid(), 0.34f);
  }

  private void paintSeries(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      GeometryV1 current,
      StaticPaintLayoutV1 staticLayout) {
    context.drawLines(current.neutralWicks, palette.accent(), 1f, 0.88f);
    context.drawLines(current.upWicks, palette.up(), 1.1f, 0.96f);
    context.drawLines(current.downWicks, palette.down(), 1.1f, 0.96f);
    context.fillBatch(current.neutralBodies, palette.accent(), 0.90f);
    context.fillBatch(current.upBodies, palette.up(), 0.96f);
    context.fillBatch(current.downBodies, palette.down(), 0.96f);
    if (staticLayout.latestDotOuter.isPositive()) {
      context.fillRounded(staticLayout.latestDotOuter, 2.8f, current.latestColor, 0.96f);
      context.fillRounded(staticLayout.latestDotInner, 2.352f * 0.5f, 0xffffffff, 0.90f);
    }
    context.drawLines(current.priceLine, palette.accent(), 2f, 0.98f);
    context.drawLines(current.ma5, palette.ma5(), 1.4f, 0.94f);
    context.drawLines(current.ma10, palette.ma10(), 1.4f, 0.94f);
    context.drawLines(current.ma20, palette.ma20(), 1.4f, 0.94f);
    paintOverlayLines(context, current, staticLayout);
  }

  private void paintOverlayLines(
      UiRenderContext context, GeometryV1 current, StaticPaintLayoutV1 staticLayout) {
    for (int index = 0; index < current.overlayLines.size(); index++) {
      OverlayLineV1 overlay = current.overlayLines.get(index);
      List<UiRenderContext.LineSegment> segments = overlay.segments;
      if (segments.isEmpty()) {
        continue;
      }
      context.drawLines(segments, overlay.argb, overlay.width, overlay.opacity);
    }
    paintOverlayLabels(context, current, staticLayout);
    paintTradeMarkers(context, staticLayout);
  }

  private void paintOverlayLabels(
      UiRenderContext context, GeometryV1 current, StaticPaintLayoutV1 staticLayout) {
    UiTheme.Colors colors = context.theme().colors();
    for (int index = 0; index < staticLayout.overlayLabels.size(); index++) {
      OverlayLabelLayout label = staticLayout.overlayLabels.get(index);
      if (label.connector) {
        context.drawLine(
            current.layout.primary.right() - 2f,
            label.lineY,
            current.layout.primary.right() - 4f,
            label.rect.y() + OVERLAY_LABEL_HEIGHT * 0.5f,
            label.argb,
            1f,
            0.8f);
      }
      // 指标浮签是叠在曲线上的小面板：不透明 surface 面层保证可读，线的语义色只混入
      // 外圈；三层压缩装甲边替代“白底 + 细彩线”，同时不改 label.textRect 边界。
      UiRoundedGlassPaintV1.fillPanel(
          context, label.rect, colors.surface(), 1f, 8f, label.argb, 0.56f);
      context.drawText(
          label.text,
          label.textRect,
          BODY_FONT,
          colors.readableText(label.argb, colors.surface()),
          1f,
          UiTextAlignment.RIGHT);
    }
  }

  private void paintTradeMarkers(UiRenderContext context, StaticPaintLayoutV1 staticLayout) {
    UiTheme.Colors themeColors = context.theme().colors();
    int background = themeColors.background();
    for (int index = 0; index < staticLayout.markerLayouts.size(); index++) {
      MarkerLayout layout = staticLayout.markerLayouts.get(index);
      TradeMarkerV1 marker = layout.marker;
      context.drawLine(marker.x, marker.y, layout.edgeX, layout.edgeY, marker.argb, 1f, 0.82f);
      context.fillRounded(layout.anchorOuter, 2.7f, background, 0.94f);
      context.fillRounded(layout.anchorInner, 1.6f, marker.argb, 0.98f);
      // 买卖点圆点仍是数据图形，圆角保留；承载 B/S 代码的胶囊标签属于文字组件，
      // 改用压缩装甲面，避免主图表里再出现与按钮同款的圆角胶囊。
      float capsuleRadius = Math.min(4f, layout.capsule.height() * 0.35f);
      float capsuleLarge = UiRoundedGlassPaintV1.armorLargeCut(layout.capsule, capsuleRadius);
      float capsuleSmall = UiRoundedGlassPaintV1.armorSmallCut(capsuleLarge);
      UiRoundedGlassPaintV1.fillArmorControl(
          context,
          layout.capsule,
          capsuleLarge,
          capsuleSmall,
          capsuleLarge,
          capsuleSmall,
          marker.argb,
          0.94f,
          marker.argb,
          0.28f);
      context.drawText(
          layout.fittedCode,
          layout.textRect,
          UI_FONT,
          themeColors.inkFor(marker.argb),
          1f,
          UiTextAlignment.CENTER);
    }
  }

  private void paintIndicatorsAndVolume(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      GeometryV1 current,
      FramePaintLayoutV1 frameLayout,
      HoverPaintLayoutV1 hoverLayout) {
    if (current.layout.volume.isPositive()) {
      UiRect pane = current.layout.volume;
      context.pushClip(pane);
      try {
        context.fillBatch(current.volumeBase, palette.grid(), 0.36f);
        context.fillBatch(current.neutralVolumes, palette.accent(), 0.55f);
        context.fillBatch(current.upVolumes, palette.up(), 0.74f);
        context.fillBatch(current.downVolumes, palette.down(), 0.74f);
        context.drawLines(current.volumeMa5, palette.ma5(), 1.15f, 0.92f);
        context.drawLines(current.volumeMa10, palette.ma10(), 1.15f, 0.92f);
        if (hoverLayout.volumeHighlight.isPositive()) {
          context.fillRounded(hoverLayout.volumeHighlight, 2f, palette.text(), 0.14f);
          context.strokeRounded(hoverLayout.volumeHighlight, 2f, palette.text(), 1f, 0.58f);
        }
      } finally {
        context.popClip();
      }
      paintPaneLegend(context, frameLayout.volumeLegend);
    }
    if (current.layout.indicator.isPositive()) {
      UiRect pane = current.layout.indicator;
      context.pushClip(pane);
      try {
        context.fillBatch(current.indicatorGrid, palette.grid(), 0.36f);
        context.fillBatch(current.indicatorUpBars, palette.up(), 0.7f);
        context.fillBatch(current.indicatorDownBars, palette.down(), 0.7f);
        context.drawLines(current.indicatorLine1, palette.ma5(), 1.3f, 0.94f);
        context.drawLines(current.indicatorLine2, palette.ma10(), 1.3f, 0.94f);
        context.drawLines(current.indicatorLine3, palette.ma20(), 1.3f, 0.94f);
      } finally {
        context.popClip();
      }
      paintPaneLegend(context, frameLayout.indicatorLegend);
    }
  }

  private static void paintPaneLegend(UiRenderContext context, PaneLegendLayoutV1 layout) {
    if (!layout.present) {
      return;
    }
    UiTheme.Colors colors = context.theme().colors();
    // 成交量/指标图例底签覆盖在绘图区上方，必须遮住网格但不应呈现为细框便签；
    // 使用不透明 surface 面层与压缩实体边，子文本仍按原布局叠在安全区内。
    UiRoundedGlassPaintV1.fillPanel(
        context, layout.veil, colors.surface(), 1f, 5f, colors.border(), 0.20f);
    paintTextParts(context, layout.paintedParts);
    if (!layout.paintedParts.drewAny && layout.hasFallback) {
      context.drawText(
          layout.fallbackText,
          layout.fallbackRect,
          BODY_FONT,
          layout.fallbackColor,
          1f,
          UiTextAlignment.LEFT);
    }
  }

  private void paintEventMarkers(
      UiRenderContext context, PriceChartContentV1.PaletteV1 palette, GeometryV1 current) {
    context.drawLines(current.eventNeutral, palette.accent(), 1.5f, 0.92f);
    context.drawLines(current.eventUp, palette.up(), 1.5f, 0.92f);
    context.drawLines(current.eventDown, palette.down(), 1.5f, 0.92f);
  }

  private void paintCrosshair(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      HoverPaintLayoutV1 hoverLayout) {
    if (!hoverLayout.crosshairActive) {
      return;
    }
    context.drawLines(hoverLayout.crosshairVertical, palette.muted(), 1f, 0.72f);
    context.drawLines(hoverLayout.crosshairHorizontal, palette.muted(), 1f, 0.64f);
  }

  private void paintPriceAxis(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      StaticPaintLayoutV1 staticLayout,
      HoverPaintLayoutV1 hoverLayout) {
    UiTheme.Colors colors = context.theme().colors();
    for (int index = 0; index < hoverLayout.tickPlacements.size(); index++) {
      TickPlacementV1 placement = hoverLayout.tickPlacements.get(index);
      context.drawText(
          placement.seed.fittedPrice,
          placement.priceRect,
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.RIGHT);
      if (placement.seed.hasPercent) {
        context.drawText(
            placement.seed.fittedPercent,
            placement.percentRect,
            BODY_FONT,
            placement.seed.color,
            1f,
            UiTextAlignment.RIGHT);
      }
    }
    GeometryV1 current = staticLayout.geometry;
    UiRect primary = current.layout.primary;
    if (staticLayout.latestTag.isPositive()) {
      context.drawLine(
          primary.x(),
          staticLayout.latestLineY,
          staticLayout.latestTag.x(),
          staticLayout.latestLineY,
          current.latestColor,
          1.2f,
          0.92f);
      drawTagConnector(
          context, staticLayout.latestTag, staticLayout.latestLineY, current.latestColor);
      UiRoundedGlassPaintV1.fillPanel(
          context, staticLayout.latestTag, current.latestColor, 1f, 4f, current.latestColor, 0.36f);
      context.drawText(
          staticLayout.latestPriceText,
          staticLayout.latestPriceTextRect,
          BODY_FONT,
          colors.inkFor(current.latestColor),
          1f,
          UiTextAlignment.RIGHT);
    }
    if (hoverLayout.previousCloseTag.isPositive()) {
      if (Float.isFinite(staticLayout.previousCloseY)) {
        context.drawLines(staticLayout.previousCloseDash, palette.muted(), 1f, 0.58f);
        drawTagConnector(
            context, hoverLayout.previousCloseTag, staticLayout.previousCloseY, palette.muted());
      }
      UiRoundedGlassPaintV1.fillPanel(
          context, hoverLayout.previousCloseTag, colors.surface(), 1f, 4f, palette.muted(), 0.46f);
      context.drawText(
          staticLayout.previousCloseText,
          hoverLayout.previousCloseTextRect,
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.RIGHT);
    }
    if (hoverLayout.cursorPriceTag.isPositive()) {
      context.drawLine(
          primary.x(),
          hoverLayout.cursorLineY,
          hoverLayout.cursorPriceTag.x(),
          hoverLayout.cursorLineY,
          palette.text(),
          1f,
          0.76f);
      drawTagConnector(
          context, hoverLayout.cursorPriceTag, hoverLayout.cursorLineY, palette.text());
      UiRoundedGlassPaintV1.fillPanel(
          context, hoverLayout.cursorPriceTag, palette.text(), 1f, 4f, palette.text(), 0.34f);
      context.drawText(
          hoverLayout.cursorPriceText,
          hoverLayout.cursorPriceTextRect,
          BODY_FONT,
          colors.inkFor(palette.text()),
          1f,
          UiTextAlignment.RIGHT);
    }
  }

  private static void drawTagConnector(
      UiRenderContext context, UiRect tag, float lineY, int color) {
    float tagCenter = tag.y() + tag.height() * 0.5f;
    if (Math.abs(tagCenter - lineY) > 1.5f) {
      context.drawLine(tag.x() - 2f, lineY, tag.x(), tagCenter, color, 1f, 0.74f);
    }
  }

  private static List<UiRenderContext.LineSegment> dashedHorizontal(
      float startX, float endX, float y, float dash, float gap) {
    List<UiRenderContext.LineSegment> result = new ArrayList<UiRenderContext.LineSegment>();
    if (!(endX > startX) || dash <= 0f || gap < 0f || !Float.isFinite(y)) {
      return result;
    }
    for (float x = startX; x < endX; x += dash + gap) {
      result.add(new UiRenderContext.LineSegment(x, y, Math.min(endX, x + dash), y));
    }
    return result;
  }

  private void paintTradePnlShelf(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      StaticPaintLayoutV1 staticLayout,
      HoverPaintLayoutV1 hoverLayout) {
    ShelfLayoutV1 shelfLayout = staticLayout.shelf;
    if (!shelfLayout.present) {
      return;
    }
    context.pushClip(shelfLayout.lane);
    try {
      context.fill(shelfLayout.lane, palette.info(), 0.075f);
      context.fill(shelfLayout.topRule, palette.info(), 0.20f);
      context.fill(shelfLayout.bottomRule, palette.grid(), 0.72f);
      context.fill(shelfLayout.axisDivider, palette.grid(), 0.80f);
      if (shelfLayout.laneLabelVisible) {
        context.fillRounded(shelfLayout.laneDot, 2f, palette.info(), 0.94f);
        context.drawText(
            shelfLayout.laneLabel,
            shelfLayout.laneLabelRect,
            BODY_FONT,
            palette.info(),
            1f,
            UiTextAlignment.LEFT);
      }
      context.drawText(
          shelfLayout.laneCount,
          shelfLayout.laneCountRect,
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.RIGHT);
      if (shelfLayout.emptyLabelVisible) {
        context.drawText(
            shelfLayout.emptyLabel,
            shelfLayout.emptyLabelRect,
            BODY_FONT,
            palette.muted(),
            0.95f,
            UiTextAlignment.LEFT);
      }
      for (int index = 0; index < shelfLayout.tags.size(); index++) {
        TradePnlTagV1 tag = shelfLayout.tags.get(index);
        UiRect rect = tag.rect;
        if (tag.connector) {
          context.drawLine(
              tag.anchorX,
              shelfLayout.shelf.y(),
              rect.x() + rect.width() * 0.5f,
              rect.y() + 1f,
              palette.warm(),
              1f,
              0.48f);
        }
        boolean active =
            tag.summary != null
                && hoverLayout.hoveredTradeFillId != null
                && hoverLayout.hoveredTradeFillId.equals(tag.summary.closeFillId());
        UiTheme.Colors colors = context.theme().colors();
        int fillColor =
            TradingWorkstationPaletteV1.mixRgb(
                colors.warm(), colors.surface(), active ? 0.78f : 0.88f);
        // 已实现盈亏小签沿用统一实体边；悬停项提高外圈暖色混入比例而非额外叠一道亮线，
        // 因而矩形尺寸、文字基线和命中区域都保持不变。
        UiRoundedGlassPaintV1.fillPanel(
            context, rect, fillColor, 1f, 4f, palette.warm(), active ? 0.78f : 0.48f);
        UiRoundedGlassPaintV1.fillArmor(context, tag.accentRect, palette.warm(), 0.90f, 1f);
        int textColor;
        if (tag.summary == null) {
          textColor = colors.readableText(palette.muted(), fillColor);
        } else {
          textColor =
              colors.readableText(
                  tag.realizedPnl > 0L
                      ? palette.up()
                      : tag.realizedPnl < 0L ? palette.down() : palette.text(),
                  fillColor);
        }
        context.drawText(
            tag.fittedText, tag.textRect, UI_FONT, textColor, 1f, UiTextAlignment.LEFT);
      }
    } finally {
      context.popClip();
    }
  }

  private static List<TradePnlTagV1> fitTradePnlTags(
      List<TradePnlTagV1> candidates,
      UiRenderContext context,
      PriceChartContentV1.CopyV1 copy,
      UiRect shelf) {
    float available = Math.max(1f, shelf.width() - 4f);
    float total = totalTradeTagWidth(candidates);
    if (total <= available) {
      return new ArrayList<TradePnlTagV1>(candidates);
    }
    float aggregateReserve = TRADE_PNL_MAX_WIDTH + TRADE_PNL_TAG_GAP;
    float used = aggregateReserve;
    int keep = 0;
    for (int index = candidates.size() - 1; index >= 0; index--) {
      float cost = candidates.get(index).width + TRADE_PNL_TAG_GAP;
      if (used + cost > available) {
        break;
      }
      used += cost;
      keep++;
    }
    if (keep == 0) {
      return Collections.emptyList();
    }
    List<TradePnlTagV1> display = new ArrayList<TradePnlTagV1>(keep + 1);
    int omitted = candidates.size() - keep;
    if (omitted > 0) {
      String moreText = copy.tradeMoreLabel(omitted);
      float moreWidth =
          clamp(
              context.textWidth(moreText, UI_FONT) + 24f, TRADE_PNL_MIN_WIDTH, TRADE_PNL_MAX_WIDTH);
      display.add(
          new TradePnlTagV1(
              null, -1, moreText, 0L, moreWidth, TRADE_PNL_TAG_HEIGHT, shelf.x() + 2f));
    }
    display.addAll(candidates.subList(candidates.size() - keep, candidates.size()));
    return display;
  }

  private static float totalTradeTagWidth(List<TradePnlTagV1> tags) {
    if (tags.isEmpty()) {
      return 0f;
    }
    float total = TRADE_PNL_TAG_GAP * (tags.size() - 1);
    for (TradePnlTagV1 tag : tags) {
      total += tag.width;
    }
    return total;
  }

  private static void layoutTradePnlTags(List<TradePnlTagV1> tags, UiRect shelf) {
    float left = shelf.x() + 2f;
    float right = shelf.right() - 2f;
    float cursor = left;
    for (TradePnlTagV1 tag : tags) {
      tag.y = shelf.y() + (shelf.height() - tag.height) * 0.5f;
      tag.x = Math.max(tag.desiredX, cursor);
      tag.x = Math.min(tag.x, Math.max(left, right - tag.width));
      cursor = tag.x + tag.width + TRADE_PNL_TAG_GAP;
    }
    for (int index = tags.size() - 2; index >= 0; index--) {
      TradePnlTagV1 tag = tags.get(index);
      TradePnlTagV1 next = tags.get(index + 1);
      float ceiling = next.x - tag.width - TRADE_PNL_TAG_GAP;
      if (tag.x > ceiling) {
        tag.x = ceiling;
      }
    }
    if (!tags.isEmpty() && tags.get(0).x < left) {
      float shift = left - tags.get(0).x;
      for (TradePnlTagV1 tag : tags) {
        tag.x += shift;
      }
    }
  }

  private void paintTradeCard(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      HoverPaintLayoutV1 hoverLayout) {
    TradeCardRenderV1 card = hoverLayout.tradeCard;
    if (card == null) {
      tradeCardBounds = UiRect.EMPTY;
      return;
    }
    tradeCardBounds = card.card;
    context.drawLines(card.guide, palette.warm(), 1.15f, 0.88f);
    UiTheme.Colors colors = context.theme().colors();
    context.fillRounded(card.dotOuter, 3.5f, colors.surface(), 0.98f);
    context.strokeRounded(card.dotOuter, 3.5f, palette.warm(), 1.5f, 0.96f);
    context.fillRounded(card.dotInner, 1.6f, palette.warm(), 0.98f);
    // 交易结果卡覆盖在行情绘图区上，必须比普通浮签更高一档；不透明 surface 面层配合
    // 三层实体边和暖色焦点外圈，取代平底加外侧描边的旧浮窗结构。
    UiRoundedGlassPaintV1.fillPanel(
        context, card.card, colors.surface(), 1f, 10f, palette.warm(), 0.54f);
    paintCardLabeledValue(context, card.pnlValue, palette);
    if (card.hasReturn) {
      context.drawText(
          card.returnText,
          card.returnTextRect,
          BODY_FONT,
          card.pnlValue.valueColor,
          1f,
          UiTextAlignment.RIGHT);
    }
    paintCardLabeledValue(context, card.holdingValue, palette);
    context.fill(card.divider, colors.border(), 0.55f);
    context.drawText(
        card.pricesText, card.pricesRect, UI_FONT, palette.text(), 1f, UiTextAlignment.LEFT);
    context.drawText(
        card.datesText, card.datesRect, BODY_FONT, palette.muted(), 1f, UiTextAlignment.LEFT);
  }

  private static void paintCardLabeledValue(
      UiRenderContext context,
      CardLabeledValueLayoutV1 layout,
      PriceChartContentV1.PaletteV1 palette) {
    context.drawText(
        layout.labelText, layout.labelRect, BODY_FONT, palette.muted(), 1f, UiTextAlignment.LEFT);
    context.drawText(
        layout.valueText,
        layout.valueRect,
        layout.valueFont,
        layout.valueColor,
        1f,
        UiTextAlignment.LEFT);
    if (layout.emphasized) {
      context.drawText(
          layout.valueText,
          layout.emphasizedValueRect,
          layout.valueFont,
          layout.valueColor,
          1f,
          UiTextAlignment.LEFT);
    }
  }

  private PriceChartTradeSummaryV1.SummaryV1 tradeSummaryForHover(
      List<PriceChartProjectedSeriesV1.CandleV1> visible) {
    if (hoveredTradeFillId != null) {
      for (PriceChartTradeSummaryV1.SummaryV1 summary : content.tradeSummaries()) {
        if (hoveredTradeFillId.equals(summary.closeFillId())) {
          return summary;
        }
      }
    }
    PriceChartTradeSummaryV1.SummaryV1 best = null;
    for (PriceChartTradeSummaryV1.SummaryV1 summary : content.tradeSummaries()) {
      int closeIndex = candleIndexForTimestamp(visible, summary.closeDayId(), summary.closeTick());
      if (closeIndex != hoveredIndex) {
        continue;
      }
      if (best == null
          || summary.closeDayId() > best.closeDayId()
          || summary.closeDayId() == best.closeDayId() && summary.closeTick() > best.closeTick()
          || summary.closeDayId() == best.closeDayId()
              && summary.closeTick() == best.closeTick()
              && summary.closeFillId().compareTo(best.closeFillId()) > 0) {
        best = summary;
      }
    }
    return best;
  }

  private static int candleIndexForTimestamp(
      List<PriceChartProjectedSeriesV1.CandleV1> visible, long dayId, long tick) {
    for (int index = 0; index < visible.size(); index++) {
      PriceChartProjectedSeriesV1.CandleV1 candle = visible.get(index);
      boolean beforeStart =
          dayId < candle.startDayId() || dayId == candle.startDayId() && tick < candle.startTick();
      if (beforeStart) {
        continue;
      }
      boolean afterEnd =
          dayId > candle.endDayId() || dayId == candle.endDayId() && tick > candle.endTick();
      if (!afterEnd) {
        return index;
      }
    }
    return -1;
  }

  private static List<UiRect> tradeCandleObstacles(GeometryV1 current) {
    List<UiRect> result = new ArrayList<UiRect>();
    result.addAll(current.upBodies);
    result.addAll(current.downBodies);
    result.addAll(current.neutralBodies);
    addWickObstacles(result, current.upWicks);
    addWickObstacles(result, current.downWicks);
    addWickObstacles(result, current.neutralWicks);
    return result;
  }

  private static void addWickObstacles(
      List<UiRect> output, List<UiRenderContext.LineSegment> wicks) {
    for (UiRenderContext.LineSegment wick : wicks) {
      float x = Math.min(wick.x1(), wick.x2()) - 1.5f;
      float y = Math.min(wick.y1(), wick.y2());
      float width = Math.max(3f, Math.abs(wick.x2() - wick.x1()) + 3f);
      float height = Math.max(1f, Math.abs(wick.y2() - wick.y1()));
      output.add(UiRect.of(x, y, width, height));
    }
  }

  private static UiRect chooseTradeCardBounds(
      UiRect primary,
      float width,
      float height,
      float anchorX,
      float anchorY,
      List<UiRect> candleObstacles,
      List<UiRect> labelObstacles) {
    float margin = 6f;
    float minX = primary.x() + margin;
    float maxX = Math.max(minX, primary.right() - width - margin);
    float minY = primary.y() + margin;
    float maxY = Math.max(minY, primary.bottom() - height - margin);
    float gap = 10f;
    float[] xs = {anchorX + gap, anchorX - width - gap, minX, maxX, anchorX - width * 0.5f};
    float[] ys = {anchorY - height - gap, anchorY + gap, minY, maxY, anchorY - height * 0.5f};
    UiRect best = UiRect.EMPTY;
    float bestCost = Float.POSITIVE_INFINITY;
    for (float requestedX : xs) {
      float x = clamp(requestedX, minX, maxX);
      for (float requestedY : ys) {
        float y = clamp(requestedY, minY, maxY);
        UiRect candidate = UiRect.of(x, y, width, height);
        float cost =
            overlapArea(candidate, labelObstacles) * 8f + overlapArea(candidate, candleObstacles);
        float centerX = candidate.x() + candidate.width() * 0.5f;
        float centerY = candidate.y() + candidate.height() * 0.5f;
        float distance = Math.abs(centerX - anchorX) + Math.abs(centerY - anchorY);
        cost += distance * 0.001f;
        if (cost < bestCost) {
          bestCost = cost;
          best = candidate;
        }
      }
    }
    return best;
  }

  private static float overlapArea(UiRect candidate, List<UiRect> obstacles) {
    float area = 0f;
    for (UiRect obstacle : obstacles) {
      if (obstacle == null || !obstacle.isPositive()) {
        continue;
      }
      float left = Math.max(candidate.x(), obstacle.x());
      float top = Math.max(candidate.y(), obstacle.y());
      float right = Math.min(candidate.right(), obstacle.right());
      float bottom = Math.min(candidate.bottom(), obstacle.bottom());
      if (right > left && bottom > top) {
        area += (right - left) * (bottom - top);
      }
    }
    return area;
  }

  private static float[] nearestCardEdge(UiRect card, float anchorX, float anchorY) {
    if (anchorX <= card.x()
        || anchorX >= card.right()
        || anchorY <= card.y()
        || anchorY >= card.bottom()) {
      return new float[] {
        clamp(anchorX, card.x(), card.right()), clamp(anchorY, card.y(), card.bottom())
      };
    }
    float left = Math.abs(anchorX - card.x());
    float right = Math.abs(card.right() - anchorX);
    float top = Math.abs(anchorY - card.y());
    float bottom = Math.abs(card.bottom() - anchorY);
    if (left <= right && left <= top && left <= bottom) {
      return new float[] {card.x(), anchorY};
    }
    if (right <= top && right <= bottom) {
      return new float[] {card.right(), anchorY};
    }
    if (top <= bottom) {
      return new float[] {anchorX, card.y()};
    }
    return new float[] {anchorX, card.bottom()};
  }

  private static List<UiRenderContext.LineSegment> dashedSegment(
      float startX, float startY, float endX, float endY, float dash, float gap) {
    List<UiRenderContext.LineSegment> result = new ArrayList<UiRenderContext.LineSegment>();
    float dx = endX - startX;
    float dy = endY - startY;
    float length = (float) Math.sqrt(dx * dx + dy * dy);
    if (!(length > 0.5f) || dash <= 0f || gap < 0f) {
      return result;
    }
    float unitX = dx / length;
    float unitY = dy / length;
    for (float offset = 0f; offset < length; offset += dash + gap) {
      float finish = Math.min(length, offset + dash);
      result.add(
          new UiRenderContext.LineSegment(
              startX + unitX * offset,
              startY + unitY * offset,
              startX + unitX * finish,
              startY + unitY * finish));
    }
    return result;
  }

  private void paintAxisAndLegend(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      StaticPaintLayoutV1 staticLayout,
      FramePaintLayoutV1 frameLayout,
      HoverPaintLayoutV1 hoverLayout) {
    UiTheme.Colors colors = context.theme().colors();
    if (!staticLayout.latestDateTag.isPositive()) {
      return;
    }
    for (int index = 0; index < staticLayout.dateLabels.size(); index++) {
      DateLabelRenderV1 label = staticLayout.dateLabels.get(index);
      if (overlapsWithGap(label.rect, staticLayout.latestDateTag, 2f)
          || (hoverLayout.cursorDateTag.isPositive()
              && overlapsWithGap(label.rect, hoverLayout.cursorDateTag, 2f))) {
        continue;
      }
      context.drawText(
          label.text, label.rect, BODY_FONT, palette.muted(), 1f, UiTextAlignment.CENTER);
    }
    if (!staticLayout.helpText.isEmpty()) {
      context.drawText(
          staticLayout.helpText,
          staticLayout.helpRect,
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.LEFT);
    }
    // 常驻最新日期深色标签。
    UiRoundedGlassPaintV1.fillPanel(
        context, staticLayout.latestDateTag, palette.text(), 1f, 4f, palette.text(), 0.30f);
    context.drawText(
        staticLayout.latestDateText,
        staticLayout.latestDateTextRect,
        BODY_FONT,
        colors.inkFor(palette.text()),
        1f,
        UiTextAlignment.CENTER);
    if (hoverLayout.cursorDateTag.isPositive()) {
      UiRoundedGlassPaintV1.fillPanel(
          context, hoverLayout.cursorDateTag, palette.text(), 1f, 4f, palette.text(), 0.30f);
      context.drawText(
          frameLayout.cursorDateText,
          hoverLayout.cursorDateTextRect,
          BODY_FONT,
          colors.inkFor(palette.text()),
          1f,
          UiTextAlignment.CENTER);
    }
  }

  private static boolean overlapsWithGap(UiRect left, UiRect right, float gap) {
    if (!left.isPositive() || !right.isPositive()) {
      return false;
    }
    return left.x() < right.right() + gap
        && right.x() < left.right() + gap
        && left.y() < right.bottom() + gap
        && right.y() < left.bottom() + gap;
  }

  private static UiRect placeAlongY(
      float x,
      float targetTop,
      float width,
      float height,
      float minimumY,
      float maximumY,
      List<UiRect> obstacles,
      float gap) {
    if (!(width > 0f) || !(height > 0f)) {
      return UiRect.EMPTY;
    }
    float maxTop = Math.max(minimumY, maximumY);
    float target = clamp(targetTop, minimumY, maxTop);
    UiRect fallback = UiRect.of(x, target, width, height);
    if (isFree(fallback, obstacles, gap)) {
      return fallback;
    }
    float limit = Math.max(1f, maxTop - minimumY);
    for (float delta = 1f; delta <= limit; delta += 1f) {
      float below = clamp(target + delta, minimumY, maxTop);
      UiRect belowRect = UiRect.of(x, below, width, height);
      if (isFree(belowRect, obstacles, gap)) {
        return belowRect;
      }
      float above = clamp(target - delta, minimumY, maxTop);
      if (Float.compare(above, below) != 0) {
        UiRect aboveRect = UiRect.of(x, above, width, height);
        if (isFree(aboveRect, obstacles, gap)) {
          return aboveRect;
        }
      }
      if (below == maxTop && above == minimumY) {
        break;
      }
    }
    return fallback;
  }

  private static boolean isFree(UiRect candidate, List<UiRect> obstacles, float gap) {
    if (obstacles == null || obstacles.isEmpty()) {
      return true;
    }
    for (UiRect obstacle : obstacles) {
      if (overlapsWithGap(candidate, obstacle, gap)) {
        return false;
      }
    }
    return true;
  }

  private boolean handleWheel(UiInputEventV1 event) {
    if (!bounds().contains(event.x(), event.y())) {
      return false;
    }
    float pointerX =
        Math.max(plotLayout.primary.x(), Math.min(plotLayout.primary.right(), event.x()));
    float pointerY =
        Math.max(plotLayout.primary.y(), Math.min(plotLayout.primary.bottom(), event.y()));
    boolean zoomIn = event.wheelDelta() > 0f;
    float xAnchor =
        clamp(
            (pointerX - plotLayout.primary.x()) / Math.max(1f, plotLayout.primary.width()), 0f, 1f);
    float yAnchor =
        clamp(
            1f - (pointerY - plotLayout.primary.y()) / Math.max(1f, plotLayout.primary.height()),
            0f,
            1f);
    boolean control = event.hasModifier(UiInputEventV1.MODIFIER_CONTROL);
    boolean shift = event.hasModifier(UiInputEventV1.MODIFIER_SHIFT);
    boolean changed = false;
    if (control || shift) {
      PriceChartViewportV1 next = horizontal.zoomAt(xAnchor, zoomIn);
      if (!next.equals(horizontal)) {
        horizontal = next;
        changed = true;
      }
    }
    if (control || !shift) {
      if (changed) {
        invalidateGeometryWithoutPaint();
      }
      PriceChartRenderSeriesV1 series = visibleSeries();
      PriceChartPriceViewportV1 nextVertical =
          vertical.zoomAt(yAnchor, zoomIn, series.renderMinimumRaw(), series.renderMaximumRaw());
      if (!nextVertical.equals(vertical)) {
        vertical = nextVertical;
        changed = true;
      }
    }
    if (!changed) {
      return false;
    }
    invalidateGeometry();
    updateHover(pointerX, pointerY);
    content.listener().changed(horizontal, vertical, true);
    return true;
  }

  private void handleDrag(float pointerX) {
    float delta = pointerX - dragLastPointerX;
    dragLastPointerX = pointerX;
    if (delta == 0f) {
      return;
    }
    float pixelsPerPoint =
        PriceChartBarGeometryV1.spacing(
            plotLayout.primary.width(), Math.max(1, horizontal.visiblePointCount()));
    int points = Math.max(1, Math.round(Math.abs(delta) / Math.max(1f, pixelsPerPoint)));
    PriceChartViewportV1 next =
        delta > 0f ? horizontal.panOlder(points) : horizontal.panNewer(points);
    if (next.equals(horizontal)) {
      return;
    }
    horizontal = next;
    invalidateGeometry();
    updateHover(
        pointerX,
        cursorY > 0f ? cursorY : plotLayout.primary.y() + plotLayout.primary.height() * 0.5f);
    content.listener().changed(horizontal, vertical, false);
  }

  private boolean updateHover(float pointerX, float pointerY) {
    UiRect primary = plotLayout.primary;
    int pane = paneAt(pointerX, pointerY);
    if (pane < 0) {
      return clearHover();
    }
    float previousCursorX = cursorX;
    float previousCursorY = cursorY;
    long previousCursorPrice = cursorPriceRaw;
    int previous = hoveredIndex;
    int previousPane = hoverPane;
    String previousTradeFillId = hoveredTradeFillId;
    hoverPane = pane;
    hoveredTradeFillId = null;
    UiRect hoveredRect =
        pane == 3
            ? plotLayout.tradeShelf
            : pane == 2 ? plotLayout.indicator : pane == 1 ? plotLayout.volume : primary;
    cursorY = clamp(pointerY, hoveredRect.y(), hoveredRect.bottom());
    PriceChartContentV1.FrameV1 current = frame;
    if (current == null || geometry == null || current.visibleCandles().isEmpty()) {
      ensureGeometry();
      current = frame;
    }
    GeometryV1 currentGeometry = geometry;
    if (current == null || currentGeometry == null || current.visibleCandles().isEmpty()) {
      return false;
    }
    if (pane == 0) {
      PriceChartPriceViewportV1.RangeV1 range = current.priceRange();
      float yRatio = clamp(1f - (cursorY - primary.y()) / Math.max(1f, primary.height()), 0f, 1f);
      cursorPriceRaw =
          Math.min(
              range.maximum(),
              Math.max(range.minimum(), range.minimum() + Math.round(range.span() * yRatio)));
    } else {
      cursorPriceRaw = 0L;
    }
    TradePnlTagV1 hoveredTag = pane == 3 ? tradePnlTagAt(pointerX, pointerY) : null;
    if (hoveredTag != null && hoveredTag.summary != null) {
      hoveredTradeFillId = hoveredTag.summary.closeFillId();
      hoveredIndex = hoveredTag.candleIndex;
      cursorX =
          PriceChartBarGeometryV1.centerX(
              primary.x(), primary.width(), current.visibleCandles().size(), hoveredIndex);
    } else if (content.mode() == PriceChartContentV1.ModeV1.LINE) {
      int count = current.visibleCandles().size();
      float spacing = PriceChartBarGeometryV1.spacing(primary.width(), count);
      float usedStart = primary.right() - spacing * count;
      hoveredIndex =
          count == 1
              ? 0
              : Math.min(
                  count - 1, Math.max(0, Math.round((pointerX - usedStart) / spacing - 0.5f)));
      cursorX = PriceChartBarGeometryV1.centerX(primary.x(), primary.width(), count, hoveredIndex);
    } else {
      int count = current.visibleCandles().size();
      float spacing = PriceChartBarGeometryV1.spacing(primary.width(), count);
      float clampedX = clamp(pointerX, primary.x(), primary.right());
      float usedStart = primary.right() - spacing * count;
      hoveredIndex =
          Math.min(count - 1, Math.max(0, (int) Math.floor((clampedX - usedStart) / spacing)));
      cursorX = PriceChartBarGeometryV1.centerX(primary.x(), primary.width(), count, hoveredIndex);
    }
    boolean frameMatchesHover =
        frame != null
            && frame.hoveredIndex() == hoveredIndex
            && frame.cursorPriceRaw() == cursorPriceRaw;
    if (!frameMatchesHover) {
      frame =
          buildFrame(
              currentGeometry.geometrySeries,
              currentGeometry.geometryPriceRange,
              currentGeometry.geometryVisible,
              currentGeometry.geometryActivityTotal,
              currentGeometry.geometryActivityAvailable,
              plotLayout);
    }
    return previous != hoveredIndex
        || previousPane != hoverPane
        || Float.compare(previousCursorX, cursorX) != 0
        || Float.compare(previousCursorY, cursorY) != 0
        || previousCursorPrice != cursorPriceRaw
        || !Objects.equals(previousTradeFillId, hoveredTradeFillId);
  }

  private boolean clearHover() {
    boolean changed =
        hoveredIndex >= 0 || cursorPriceRaw != 0L || hoverPane >= 0 || hoveredTradeFillId != null;
    hoveredIndex = -1;
    cursorPriceRaw = 0L;
    hoverPane = -1;
    hoveredTradeFillId = null;
    GeometryV1 current = geometry;
    if (current != null
        && plotLayout.primary.isPositive()
        && (frame == null || frame.hoveredIndex() >= 0 || frame.cursorPriceRaw() != 0L)) {
      frame =
          buildFrame(
              current.geometrySeries,
              current.geometryPriceRange,
              current.geometryVisible,
              current.geometryActivityTotal,
              current.geometryActivityAvailable,
              plotLayout);
    }
    return changed;
  }

  private int paneAt(float x, float y) {
    if (!plotLayout.primary.isPositive()) {
      return -1;
    }
    if (plotLayout.primary.contains(x, y)) {
      return 0;
    }
    if (plotLayout.tradeShelf.isPositive() && plotLayout.tradeShelf.contains(x, y)) {
      return 3;
    }
    if (plotLayout.volume.isPositive() && plotLayout.volume.contains(x, y)) {
      return 1;
    }
    if (plotLayout.indicator.isPositive() && plotLayout.indicator.contains(x, y)) {
      return 2;
    }
    return -1;
  }

  private TradePnlTagV1 tradePnlTagAt(float x, float y) {
    for (TradePnlTagV1 tag : tradePnlTags) {
      if (tag.summary == null) {
        continue;
      }
      if (x >= tag.x - 2f && x < tag.x + tag.width + 2f && y >= tag.y && y < tag.y + tag.height) {
        return tag;
      }
    }
    return null;
  }

  private void ensureGeometry() {
    if (geometry != null) {
      return;
    }
    if (content.candles().isEmpty() || !plotLayout.primary.isPositive()) {
      geometry = GeometryV1.empty(plotLayout);
      frame = null;
      return;
    }
    horizontal = horizontal.withTotalPoints(content.candles().size());
    PriceChartRenderSeriesV1 series = visibleSeries();
    PriceChartPriceViewportV1.RangeV1 range =
        vertical.apply(series.renderMinimumRaw(), series.renderMaximumRaw());
    List<PriceChartProjectedSeriesV1.CandleV1> visible =
        content.candles().subList(horizontal.startIndex(), horizontal.endExclusive());
    GeometryV1 built = buildGeometry(plotLayout, series, range, visible);
    geometry = built;
    frame =
        buildFrame(
            series,
            range,
            visible,
            built.geometryActivityTotal,
            built.geometryActivityAvailable,
            plotLayout);
  }

  private PriceChartRenderSeriesV1 visibleSeries() {
    return PriceChartRenderSeriesV1.buildVisible(
        content.candles(), horizontal.startIndex(), horizontal.endExclusive(), content.indicator());
  }

  private PriceChartContentV1.FrameV1 buildFrame(
      PriceChartRenderSeriesV1 series,
      PriceChartPriceViewportV1.RangeV1 range,
      List<PriceChartProjectedSeriesV1.CandleV1> visible,
      long activityTotal,
      boolean activityAvailable,
      PlotLayout layout) {
    int selected =
        hoveredIndex >= 0 && hoveredIndex < visible.size() ? hoveredIndex : visible.size() - 1;
    PriceChartProjectedSeriesV1.CandleV1 headerCandle = visible.get(selected);
    long open = headerCandle.open();
    long high = headerCandle.high();
    long low = headerCandle.low();
    long close = headerCandle.close();
    return new FrameBuilder()
        .viewport(horizontal)
        .priceRange(range)
        .allCandles(content.candles())
        .renderSeries(series)
        .headerCandle(headerCandle)
        .headerOhlc(open, high, low, close)
        .hoveredIndex(hoveredIndex)
        .cursorPriceRaw(cursorPriceRaw)
        .activity(activityTotal, activityAvailable)
        .volumeMovingAverages(
            volumeAverage(content.candles(), horizontal.startIndex() + selected, 5),
            volumeAverage(content.candles(), horizontal.startIndex() + selected, 10))
        .indicator(content.indicator())
        .build();
  }

  private static OptionalLong volumeAverage(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, int index, int window) {
    if (candles == null || window <= 0 || index < window - 1 || index >= candles.size()) {
      return OptionalLong.empty();
    }
    long sum = 0L;
    for (int offset = index - window + 1; offset <= index; offset++) {
      long volume = candles.get(offset).volumeUnits();
      if (volume <= 0L) {
        return OptionalLong.empty();
      }
      if (sum > Long.MAX_VALUE - volume) {
        sum = Long.MAX_VALUE;
      } else {
        sum += volume;
      }
    }
    return OptionalLong.of(sum / window);
  }

  private GeometryV1 buildGeometry(
      PlotLayout layout,
      PriceChartRenderSeriesV1 series,
      PriceChartPriceViewportV1.RangeV1 range,
      List<PriceChartProjectedSeriesV1.CandleV1> visible) {
    List<UiRect> gridRects = new ArrayList<UiRect>();
    List<PriceChartAxisScaleV1.TickV1> gridTicks =
        PriceChartAxisScaleV1.ticks(range.minimum(), range.maximum(), TICK_COUNT);
    if (gridTicks.isEmpty()) {
      gridRects.add(UiRect.of(layout.primary.x(), layout.primary.y(), layout.primary.width(), 1f));
      gridRects.add(
          UiRect.of(layout.primary.x(), layout.primary.bottom() - 1f, layout.primary.width(), 1f));
    } else {
      for (PriceChartAxisScaleV1.TickV1 tick : gridTicks) {
        float y = layout.primary.bottom() - layout.primary.height() * tick.ratio();
        gridRects.add(
            UiRect.of(
                layout.primary.x(),
                clamp(y, layout.primary.y(), layout.primary.bottom()),
                layout.primary.width(),
                1f));
      }
    }
    List<UiRect> upBodies = new ArrayList<UiRect>();
    List<UiRect> downBodies = new ArrayList<UiRect>();
    List<UiRect> neutralBodies = new ArrayList<UiRect>();
    List<UiRenderContext.LineSegment> upWicks = new ArrayList<UiRenderContext.LineSegment>();
    List<UiRenderContext.LineSegment> downWicks = new ArrayList<UiRenderContext.LineSegment>();
    List<UiRenderContext.LineSegment> neutralWicks = new ArrayList<UiRenderContext.LineSegment>();
    List<UiRect> upVolumes = new ArrayList<UiRect>();
    List<UiRect> downVolumes = new ArrayList<UiRect>();
    List<UiRect> neutralVolumes = new ArrayList<UiRect>();
    List<UiRenderContext.LineSegment> priceLine = new ArrayList<UiRenderContext.LineSegment>();
    List<UiRenderContext.LineSegment> ma5 = new ArrayList<UiRenderContext.LineSegment>();
    List<UiRenderContext.LineSegment> ma10 = new ArrayList<UiRenderContext.LineSegment>();
    List<UiRenderContext.LineSegment> ma20 = new ArrayList<UiRenderContext.LineSegment>();
    List<OverlayLineV1> overlayLines = new ArrayList<OverlayLineV1>();
    List<TradeMarkerV1> markers = new ArrayList<TradeMarkerV1>();
    List<UiRect> indicatorUpBars = new ArrayList<UiRect>();
    List<UiRect> indicatorDownBars = new ArrayList<UiRect>();
    List<IndicatorSegmentV1> indicatorLines = new ArrayList<IndicatorSegmentV1>();
    List<UiRect> indicatorGrid = new ArrayList<UiRect>();
    List<UiRect> volumeBase = new ArrayList<UiRect>();
    List<UiRect> volumeBars = new ArrayList<UiRect>(visible.size());
    List<UiRenderContext.LineSegment> volumeMa5 = new ArrayList<UiRenderContext.LineSegment>();
    List<UiRenderContext.LineSegment> volumeMa10 = new ArrayList<UiRenderContext.LineSegment>();

    int count = visible.size();
    float spacing = PriceChartBarGeometryV1.spacing(layout.primary.width(), count);
    float candleWidth = PriceChartBarGeometryV1.candleBodyWidth(spacing);
    float volumeWidth = PriceChartBarGeometryV1.volumeBarWidth(spacing);
    long volumeMax = maximumActivity(visible);
    long min = range.minimum();
    long span = Math.max(1L, range.span());
    for (int index = 0; index < count; index++) {
      PriceChartProjectedSeriesV1.CandleV1 candle = visible.get(index);
      int direction = candleDirection(visible, index);
      float x =
          PriceChartBarGeometryV1.centerX(layout.primary.x(), layout.primary.width(), count, index);
      float highY = valueToY(candle.high(), layout.primary, min, span);
      float lowY = valueToY(candle.low(), layout.primary, min, span);
      UiRenderContext.LineSegment wick = new UiRenderContext.LineSegment(x, highY, x, lowY);
      if (direction > 0) {
        upWicks.add(wick);
      } else if (direction < 0) {
        downWicks.add(wick);
      } else {
        neutralWicks.add(wick);
      }
      float openY = valueToY(candle.open(), layout.primary, min, span);
      float closeY = valueToY(candle.close(), layout.primary, min, span);
      float actualHeight = Math.abs(closeY - openY);
      float bodyHeight = Math.max(1.5f, actualHeight);
      float bodyTop =
          actualHeight >= 1.5f
              ? Math.min(openY, closeY)
              : (openY + closeY) * 0.5f - bodyHeight * 0.5f;
      UiRect body =
          UiRect.of(x - candleWidth * 0.5f, bodyTop, Math.max(1f, candleWidth), bodyHeight);
      if (direction > 0) {
        upBodies.add(body);
      } else if (direction < 0) {
        downBodies.add(body);
      } else {
        neutralBodies.add(body);
      }
      if (layout.volume.isPositive() && candle.volumeUnits() > 0L) {
        float volumeHeight =
            volumeMax <= 0L
                ? 0f
                : Math.max(1f, layout.volume.height() * candle.volumeUnits() / (float) volumeMax);
        UiRect bar =
            UiRect.of(
                x - volumeWidth * 0.5f,
                layout.volume.bottom() - volumeHeight,
                Math.max(1f, volumeWidth),
                volumeHeight);
        volumeBars.add(bar);
        if (direction > 0) {
          upVolumes.add(bar);
        } else if (direction < 0) {
          downVolumes.add(bar);
        } else {
          neutralVolumes.add(bar);
        }
      } else {
        volumeBars.add(UiRect.EMPTY);
      }
    }
    if (content.mode() == PriceChartContentV1.ModeV1.LINE) {
      int size = visible.size();
      if (size == 1) {
        float y = valueToY(visible.get(0).close(), layout.primary, min, span);
        float x =
            PriceChartBarGeometryV1.centerX(layout.primary.x(), layout.primary.width(), size, 0);
        priceLine.add(
            new UiRenderContext.LineSegment(
                Math.max(layout.primary.x(), x - 2f),
                y,
                Math.min(layout.primary.right(), x + 2f),
                y));
      } else {
        for (int index = 1; index < size; index++) {
          float x1 =
              PriceChartBarGeometryV1.centerX(
                  layout.primary.x(), layout.primary.width(), size, index - 1);
          float x2 =
              PriceChartBarGeometryV1.centerX(
                  layout.primary.x(), layout.primary.width(), size, index);
          priceLine.add(
              new UiRenderContext.LineSegment(
                  x1,
                  valueToY(visible.get(index - 1).close(), layout.primary, min, span),
                  x2,
                  valueToY(visible.get(index).close(), layout.primary, min, span)));
        }
      }
    }
    appendMovingAverageSegments(series.movingAverage5(), layout.primary, min, span, count, ma5);
    appendMovingAverageSegments(series.movingAverage10(), layout.primary, min, span, count, ma10);
    appendMovingAverageSegments(series.movingAverage20(), layout.primary, min, span, count, ma20);

    long activityTotal = 0L;
    boolean activityAvailable = false;
    for (PriceChartProjectedSeriesV1.CandleV1 candle : visible) {
      if (candle.volumeUnits() > 0L) {
        activityTotal = saturatedAdd(activityTotal, candle.volumeUnits());
        activityAvailable = true;
      }
    }
    if (layout.volume.isPositive()) {
      volumeBase.add(
          UiRect.of(layout.volume.x(), layout.volume.bottom() - 1f, layout.volume.width(), 1f));
      appendVolumeMovingAverage(
          content.candles(),
          horizontal.startIndex(),
          horizontal.endExclusive(),
          layout.volume,
          volumeMax,
          5,
          volumeMa5);
      appendVolumeMovingAverage(
          content.candles(),
          horizontal.startIndex(),
          horizontal.endExclusive(),
          layout.volume,
          volumeMax,
          10,
          volumeMa10);
    }
    appendIndicatorGeometry(
        series, layout, indicatorUpBars, indicatorDownBars, indicatorGrid, indicatorLines);
    appendOverlayGeometry(visible, layout, min, span, overlayLines, markers);
    List<UiRenderContext.LineSegment> eventUpLines = new ArrayList<UiRenderContext.LineSegment>();
    List<UiRenderContext.LineSegment> eventDownLines = new ArrayList<UiRenderContext.LineSegment>();
    List<UiRenderContext.LineSegment> eventNeutralLines =
        new ArrayList<UiRenderContext.LineSegment>();
    appendEventGeometry(
        visible, layout, min, span, eventUpLines, eventDownLines, eventNeutralLines);
    long latestRaw = content.candles().get(content.candles().size() - 1).close();
    int latestDir = latestDirection();
    PriceChartContentV1.PaletteV1 palette = content.palette();
    int latestColor =
        latestDir > 0 ? palette.up() : latestDir < 0 ? palette.down() : palette.accent();
    float latestY = valueToY(latestRaw, layout.primary, min, span);
    boolean latestVisible =
        latestY >= layout.primary.y() - 0.5f && latestY <= layout.primary.bottom() + 0.5f;
    return new GeometryV1(
        layout,
        series,
        range,
        visible,
        activityTotal,
        activityAvailable,
        gridRects,
        upWicks,
        downWicks,
        neutralWicks,
        upBodies,
        downBodies,
        neutralBodies,
        priceLine,
        ma5,
        ma10,
        ma20,
        upVolumes,
        downVolumes,
        neutralVolumes,
        volumeBase,
        volumeBars,
        volumeMa5,
        volumeMa10,
        latestRaw,
        latestY,
        latestColor,
        latestVisible,
        indicatorGrid,
        indicatorUpBars,
        indicatorDownBars,
        indicatorLines,
        overlayLines,
        markers,
        eventUpLines,
        eventDownLines,
        eventNeutralLines);
  }

  private static void appendMovingAverageSegments(
      List<OptionalLong> values,
      UiRect plot,
      long minimum,
      long span,
      int count,
      List<UiRenderContext.LineSegment> output) {
    if (values == null || values.size() != count) {
      return;
    }
    for (int index = 1; index < count; index++) {
      OptionalLong previous = values.get(index - 1);
      OptionalLong current = values.get(index);
      if (!previous.isPresent() || !current.isPresent()) {
        continue;
      }
      float x1 = PriceChartBarGeometryV1.centerX(plot.x(), plot.width(), count, index - 1);
      float x2 = PriceChartBarGeometryV1.centerX(plot.x(), plot.width(), count, index);
      output.add(
          new UiRenderContext.LineSegment(
              x1,
              valueToY(previous.getAsLong(), plot, minimum, span),
              x2,
              valueToY(current.getAsLong(), plot, minimum, span)));
    }
  }

  private void appendIndicatorGeometry(
      PriceChartRenderSeriesV1 series,
      PlotLayout layout,
      List<UiRect> upBars,
      List<UiRect> downBars,
      List<UiRect> grid,
      List<IndicatorSegmentV1> lines) {
    if (!layout.indicator.isPositive()) {
      return;
    }
    if (content.indicator() == PriceChartIndicatorV1.MACD && series.macd() != null) {
      appendMacdGeometry(series.macd(), layout.indicator, upBars, downBars, grid, lines);
    } else if (content.indicator() == PriceChartIndicatorV1.KDJ && series.kdj() != null) {
      appendKdjGeometry(series.kdj(), layout.indicator, grid, lines);
    }
  }

  private static void appendMacdGeometry(
      PriceChartTechnicalIndicatorsV1.MacdSeries series,
      UiRect pane,
      List<UiRect> upBars,
      List<UiRect> downBars,
      List<UiRect> grid,
      List<IndicatorSegmentV1> lines) {
    int count = series.dif().size();
    long maximum = 1L;
    for (int index = 0; index < count; index++) {
      maximum = Math.max(maximum, Math.abs(series.dif().get(index).orElse(0L)));
      maximum = Math.max(maximum, Math.abs(series.dea().get(index).orElse(0L)));
      maximum = Math.max(maximum, Math.abs(series.histogram().get(index).orElse(0L)));
    }
    float zeroY = pane.y() + pane.height() * 0.5f;
    grid.add(UiRect.of(pane.x(), zeroY, pane.width(), 1f));
    float spacing = PriceChartBarGeometryV1.spacing(pane.width(), count);
    float barWidth = Math.max(1f, Math.min(6f, spacing * 0.55f));
    for (int index = 0; index < count; index++) {
      OptionalLong value = series.histogram().get(index);
      if (!value.isPresent()) {
        continue;
      }
      float normalized = clamp(value.getAsLong() / (float) maximum, -1f, 1f);
      float y = zeroY - normalized * pane.height() * 0.5f;
      float x = PriceChartBarGeometryV1.centerX(pane.x(), pane.width(), count, index);
      UiRect bar =
          UiRect.of(
              x - barWidth * 0.5f, Math.min(y, zeroY), barWidth, Math.max(1f, Math.abs(zeroY - y)));
      if (value.getAsLong() >= 0L) {
        upBars.add(bar);
      } else {
        downBars.add(bar);
      }
    }
    appendSignedSeriesLines(series.dif(), pane, maximum, 0, lines);
    appendSignedSeriesLines(series.dea(), pane, maximum, 1, lines);
  }

  private static void appendKdjGeometry(
      PriceChartTechnicalIndicatorsV1.KdjSeries series,
      UiRect pane,
      List<UiRect> grid,
      List<IndicatorSegmentV1> lines) {
    grid.add(UiRect.of(pane.x(), pane.y(), pane.width(), 1f));
    grid.add(UiRect.of(pane.x(), pane.y() + pane.height() * 0.5f, pane.width(), 1f));
    grid.add(UiRect.of(pane.x(), pane.bottom() - 1f, pane.width(), 1f));
    appendUnsignedSeriesLines(series.k(), pane, 0, lines);
    appendUnsignedSeriesLines(series.d(), pane, 1, lines);
    appendUnsignedSeriesLines(series.j(), pane, 2, lines);
  }

  private static void appendSignedSeriesLines(
      List<OptionalLong> values,
      UiRect pane,
      long maximum,
      int seriesIndex,
      List<IndicatorSegmentV1> output) {
    int count = values.size();
    for (int index = 1; index < count; index++) {
      if (!values.get(index - 1).isPresent() || !values.get(index).isPresent()) {
        continue;
      }
      float x1 = PriceChartBarGeometryV1.centerX(pane.x(), pane.width(), count, index - 1);
      float x2 = PriceChartBarGeometryV1.centerX(pane.x(), pane.width(), count, index);
      float n1 = 0.5f + clamp(values.get(index - 1).getAsLong() / (float) maximum, -1f, 1f) * 0.5f;
      float n2 = 0.5f + clamp(values.get(index).getAsLong() / (float) maximum, -1f, 1f) * 0.5f;
      output.add(
          new IndicatorSegmentV1(
              seriesIndex,
              new UiRenderContext.LineSegment(
                  x1, pane.bottom() - pane.height() * n1, x2, pane.bottom() - pane.height() * n2)));
    }
  }

  private static void appendUnsignedSeriesLines(
      List<OptionalLong> values, UiRect pane, int seriesIndex, List<IndicatorSegmentV1> output) {
    int count = values.size();
    for (int index = 1; index < count; index++) {
      if (!values.get(index - 1).isPresent() || !values.get(index).isPresent()) {
        continue;
      }
      float x1 = PriceChartBarGeometryV1.centerX(pane.x(), pane.width(), count, index - 1);
      float x2 = PriceChartBarGeometryV1.centerX(pane.x(), pane.width(), count, index);
      float n1 = clamp(values.get(index - 1).getAsLong() / 10_000f, 0f, 1f);
      float n2 = clamp(values.get(index).getAsLong() / 10_000f, 0f, 1f);
      output.add(
          new IndicatorSegmentV1(
              seriesIndex,
              new UiRenderContext.LineSegment(
                  x1, pane.bottom() - pane.height() * n1, x2, pane.bottom() - pane.height() * n2)));
    }
  }

  private void appendOverlayGeometry(
      List<PriceChartProjectedSeriesV1.CandleV1> visible,
      PlotLayout layout,
      long minimum,
      long span,
      List<OverlayLineV1> lines,
      List<TradeMarkerV1> markers) {
    Map<String, OverlayGroupV1> grouped = new LinkedHashMap<String, OverlayGroupV1>();
    for (PriceChartOverlayProjectionV1.OverlayV1 overlay : content.overlays()) {
      long raw = overlay.priceRaw();
      if (raw < minimum || raw > minimum + span) {
        continue;
      }
      if (overlay.kind() == PriceChartOverlayProjectionV1.Kind.CURRENT_PRICE) {
        // 最新价水平线与右轴填充价签由 paintPriceAxis 统一绘制，避免图内出现重复 cyan 标签。
        continue;
      }
      float y = valueToY(raw, layout.primary, minimum, span);
      int argb = overlayColor(content.palette(), overlay.kind());
      if (overlay.kind().marker()) {
        int candleIndex = markerCandleIndex(visible, overlay);
        if (candleIndex < 0) {
          continue;
        }
        float x =
            PriceChartBarGeometryV1.centerX(
                layout.primary.x(), layout.primary.width(), visible.size(), candleIndex);
        float centerY = clamp(y, layout.primary.y() + 10f, layout.primary.bottom() - 10f);
        String code = tradeMarkerCode(overlay.kind());
        markers.add(new TradeMarkerV1(x, centerY, code, argb));
      } else {
        String key = overlay.kind().name() + ":" + raw;
        OverlayGroupV1 group = grouped.get(key);
        if (group == null) {
          boolean emphasized =
              overlay.kind() == PriceChartOverlayProjectionV1.Kind.LIQUIDATION
                  || overlay.kind() == PriceChartOverlayProjectionV1.Kind.STOP_TRIGGER
                  || overlay.kind() == PriceChartOverlayProjectionV1.Kind.TAKE_PROFIT;
          group =
              new OverlayGroupV1(
                  overlay.kind(),
                  raw,
                  y,
                  argb,
                  overlayLineSegments(overlay.kind(), layout.primary, y),
                  emphasized ? 1.25f : 1f,
                  emphasized ? 0.92f : 0.86f);
          grouped.put(key, group);
        }
        group.sourceIds.add(overlay.sourceId());
      }
    }
    for (OverlayGroupV1 group : grouped.values()) {
      lines.add(
          new OverlayLineV1(
              group.kind,
              group.priceRaw,
              group.y,
              group.argb,
              group.segments,
              group.width,
              group.opacity,
              group.sourceIds.size()));
    }
  }

  private static List<UiRenderContext.LineSegment> overlayLineSegments(
      PriceChartOverlayProjectionV1.Kind kind, UiRect plot, float y) {
    boolean dashed =
        kind == PriceChartOverlayProjectionV1.Kind.LIQUIDATION
            || kind == PriceChartOverlayProjectionV1.Kind.STOP_TRIGGER
            || kind == PriceChartOverlayProjectionV1.Kind.TAKE_PROFIT;
    List<UiRenderContext.LineSegment> result = new ArrayList<UiRenderContext.LineSegment>();
    if (!dashed) {
      result.add(new UiRenderContext.LineSegment(plot.x(), y, plot.right(), y));
      return result;
    }
    float dash = 7f;
    float gap = 4f;
    for (float x = plot.x(); x < plot.right(); x += dash + gap) {
      result.add(new UiRenderContext.LineSegment(x, y, Math.min(plot.right(), x + dash), y));
    }
    return result;
  }

  private void appendEventGeometry(
      List<PriceChartProjectedSeriesV1.CandleV1> visible,
      PlotLayout layout,
      long minimum,
      long span,
      List<UiRenderContext.LineSegment> up,
      List<UiRenderContext.LineSegment> down,
      List<UiRenderContext.LineSegment> neutral) {
    if (content.eventInputs().isEmpty()) {
      return;
    }
    List<PriceChartEventMarkerProjectionV1.MarkerV1> projected =
        PriceChartEventMarkerProjectionV1.project(visible, content.eventInputs());
    for (PriceChartEventMarkerProjectionV1.MarkerV1 marker : projected) {
      if (marker.candleIndex() < 0 || marker.candleIndex() >= visible.size()) {
        continue;
      }
      PriceChartProjectedSeriesV1.CandleV1 candle = visible.get(marker.candleIndex());
      float x =
          PriceChartBarGeometryV1.centerX(
              layout.primary.x(), layout.primary.width(), visible.size(), marker.candleIndex());
      float highY = valueToY(candle.high(), layout.primary, minimum, span);
      float centerY = Math.max(layout.primary.y() + 7f, highY - 10f);
      float halfWidth = marker.count() > 1 ? 4.5f : 3.5f;
      UiRenderContext.LineSegment left =
          new UiRenderContext.LineSegment(x, centerY - 5f, x - halfWidth, centerY + 3f);
      UiRenderContext.LineSegment bottom =
          new UiRenderContext.LineSegment(x - halfWidth, centerY + 3f, x + halfWidth, centerY + 3f);
      UiRenderContext.LineSegment right =
          new UiRenderContext.LineSegment(x + halfWidth, centerY + 3f, x, centerY - 5f);
      List<UiRenderContext.LineSegment> target =
          marker.netPressureBps() > 0L ? up : marker.netPressureBps() < 0L ? down : neutral;
      target.add(left);
      target.add(bottom);
      target.add(right);
    }
  }

  static int overlayColor(
      PriceChartContentV1.PaletteV1 palette, PriceChartOverlayProjectionV1.Kind kind) {
    Objects.requireNonNull(palette, "palette");
    Objects.requireNonNull(kind, "kind");
    switch (kind) {
      case CURRENT_PRICE:
        return palette.accent();
      case POSITION_COST:
        return palette.info();
      case LIQUIDATION:
      case LIMIT_SELL:
      case SELL_FILL:
        return palette.down();
      case RISK_FILL:
        return palette.warm();
      case DO_T:
        return palette.accent();
      case STOP_TRIGGER:
        return palette.warm();
      case LIMIT_BUY:
      case BUY_FILL:
      case TAKE_PROFIT:
        return palette.up();
      default:
        throw new AssertionError("unreachable chart overlay kind");
    }
  }

  /** 成交标记只使用稳定单字母：B 买入、S 卖出、R 风险订单、T 做T完成腿。 */
  public static String tradeMarkerCode(PriceChartOverlayProjectionV1.Kind kind) {
    Objects.requireNonNull(kind, "kind");
    switch (kind) {
      case BUY_FILL:
        return "B";
      case SELL_FILL:
        return "S";
      case RISK_FILL:
        return "R";
      case DO_T:
        return "T";
      default:
        throw new IllegalArgumentException("chart overlay is not a fill marker: " + kind);
    }
  }

  private static int candleDirection(
      List<PriceChartProjectedSeriesV1.CandleV1> candles, int index) {
    PriceChartProjectedSeriesV1.CandleV1 candle = candles.get(index);
    int direct = Long.compare(candle.close(), candle.open());
    if (direct != 0 || index <= 0) {
      return direct;
    }
    return Long.compare(candle.close(), candles.get(index - 1).close());
  }

  private int latestDirection() {
    List<PriceChartProjectedSeriesV1.CandleV1> all = content.candles();
    PriceChartProjectedSeriesV1.CandleV1 last = all.get(all.size() - 1);
    int direct = Long.compare(last.close(), last.open());
    if (direct != 0 || all.size() < 2) {
      return direct;
    }
    return Long.compare(last.close(), all.get(all.size() - 2).close());
  }

  /** 计算可见窗口的成交量均线；warm-up 使用窗口之前的真实样本，不伪造缺失值。 */
  private static void appendVolumeMovingAverage(
      List<PriceChartProjectedSeriesV1.CandleV1> all,
      int startInclusive,
      int endExclusive,
      UiRect pane,
      long maximum,
      int window,
      List<UiRenderContext.LineSegment> output) {
    if (!pane.isPositive()
        || maximum <= 0L
        || window <= 0
        || all == null
        || all.isEmpty()
        || startInclusive < 0
        || endExclusive > all.size()
        || endExclusive - startInclusive <= 1) {
      return;
    }
    double[] averages = new double[endExclusive];
    double sum = 0d;
    for (int index = 0; index < endExclusive; index++) {
      sum += all.get(index).volumeUnits();
      if (index >= window) {
        sum -= all.get(index - window).volumeUnits();
      }
      averages[index] = index >= window - 1 ? sum / window : Double.NaN;
    }
    int count = endExclusive - startInclusive;
    for (int index = startInclusive + 1; index < endExclusive; index++) {
      double previous = averages[index - 1];
      double current = averages[index];
      if (Double.isNaN(previous) || Double.isNaN(current)) {
        continue;
      }
      int localPrevious = index - 1 - startInclusive;
      int localCurrent = index - startInclusive;
      float x1 = PriceChartBarGeometryV1.centerX(pane.x(), pane.width(), count, localPrevious);
      float x2 = PriceChartBarGeometryV1.centerX(pane.x(), pane.width(), count, localCurrent);
      float y1 =
          pane.bottom()
              - pane.height() * (float) Math.max(0d, Math.min(1d, previous / (double) maximum));
      float y2 =
          pane.bottom()
              - pane.height() * (float) Math.max(0d, Math.min(1d, current / (double) maximum));
      output.add(new UiRenderContext.LineSegment(x1, y1, x2, y2));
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

  private static long maximumActivity(List<PriceChartProjectedSeriesV1.CandleV1> candles) {
    long maximum = 0L;
    for (PriceChartProjectedSeriesV1.CandleV1 candle : candles) {
      maximum = Math.max(maximum, candle.volumeUnits());
    }
    return maximum;
  }

  private static long saturatedAdd(long left, long right) {
    if (right > 0L && left > Long.MAX_VALUE - right) {
      return Long.MAX_VALUE;
    }
    return left + right;
  }

  private PlotLayout computePlotLayout(UiRect area) {
    if (!area.isPositive() || content.candles().isEmpty()) {
      return PlotLayout.empty();
    }
    int axisWidth = area.width() < 540f ? AXIS_WIDTH_COMPACT : AXIS_WIDTH_WIDE;
    float plotWidth = Math.max(1f, area.width() - axisWidth);
    UiRect axis = UiRect.of(area.x() + plotWidth, area.y(), axisWidth, area.height());
    PriceChartVerticalBudgetV1 budget =
        PriceChartVerticalBudgetV1.resolve(
            area.height(),
            content.indicator() != PriceChartIndicatorV1.NONE,
            content.volumeVisible());
    float topInset = budget.topInset();
    float primaryTop = area.y() + topInset;
    float shelfHeight = budget.primaryPlotHeight() >= 110f ? TRADE_PNL_SHELF_HEIGHT : 0f;
    float primaryHeight = Math.max(1f, budget.primaryPlotHeight() - shelfHeight);
    UiRect primary = UiRect.of(area.x(), primaryTop, plotWidth, primaryHeight);
    UiRect tradeShelf =
        shelfHeight > 0f
            ? UiRect.of(area.x(), primary.bottom(), plotWidth, shelfHeight)
            : UiRect.EMPTY;
    float cursorY = tradeShelf.isPositive() ? tradeShelf.bottom() : primary.bottom();
    float volumeTop = cursorY + (budget.volumeHeight() > 0f ? PANEL_GAP : 0f);
    UiRect volume =
        budget.volumeHeight() > 0f
            ? UiRect.of(area.x(), volumeTop, plotWidth, budget.volumeHeight())
            : UiRect.EMPTY;
    float indicatorTop =
        (volume.isPositive() ? volume.bottom() : cursorY)
            + (budget.indicatorHeight() > 0f ? PANEL_GAP : 0f);
    UiRect indicator =
        budget.indicatorHeight() > 0f
            ? UiRect.of(area.x(), indicatorTop, plotWidth, budget.indicatorHeight())
            : UiRect.EMPTY;
    float dateAxisY = area.y() + area.height() - budget.bottomInset() + 2f;
    float helpY =
        Math.max(
            area.y() + area.height() - 18f,
            Math.max(area.y() + area.height() - 36f, dateAxisY + 15f) + 16f);
    return new PlotLayout(primary, axis, tradeShelf, volume, indicator, dateAxisY, helpY);
  }

  private static float valueToY(long raw, UiRect plot, long minimum, long span) {
    float normalized = span <= 0L ? 0.5f : clamp((raw - minimum) / (float) span, 0f, 1f);
    return plot.bottom() - plot.height() * normalized;
  }

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }

  private void invalidateGeometryWithoutPaint() {
    geometry = null;
    frame = null;
    staticPaintLayout = null;
    framePaintLayout = null;
    hoverPaintLayout = null;
    formattedCursorPriceLayout = null;
    formattedCursorPriceRaw = Long.MIN_VALUE;
    formattedCursorPriceText = "";
    tradeCardCacheLayout = null;
    tradeCardCacheIndex = Integer.MIN_VALUE;
    tradeCardCachePane = Integer.MIN_VALUE;
    tradeCardCacheFillId = null;
    tradeCardCacheInitialized = false;
    tradeCardCache = null;
  }

  private void invalidateGeometry() {
    geometry = null;
    frame = null;
    staticPaintLayout = null;
    framePaintLayout = null;
    hoverPaintLayout = null;
    formattedCursorPriceLayout = null;
    formattedCursorPriceRaw = Long.MIN_VALUE;
    formattedCursorPriceText = "";
    tradeCardCacheLayout = null;
    tradeCardCacheIndex = Integer.MIN_VALUE;
    tradeCardCachePane = Integer.MIN_VALUE;
    tradeCardCacheFillId = null;
    tradeCardCacheInitialized = false;
    tradeCardCache = null;
    overlayLabelBounds = Collections.emptyList();
    priceAxisLabelBounds = Collections.emptyList();
    markerBounds = Collections.emptyList();
    tradePnlTags = Collections.emptyList();
    tradePnlTagBounds = Collections.emptyList();
    invalidate(bounds());
  }

  private static final class PlotLayout {
    private final UiRect primary;
    private final UiRect axis;
    private final UiRect tradeShelf;
    private final UiRect volume;
    private final UiRect indicator;
    private final float dateAxisY;
    private final float helpY;

    private PlotLayout(
        UiRect primary,
        UiRect axis,
        UiRect tradeShelf,
        UiRect volume,
        UiRect indicator,
        float dateAxisY,
        float helpY) {
      this.primary = primary;
      this.axis = axis;
      this.tradeShelf = tradeShelf;
      this.volume = volume;
      this.indicator = indicator;
      this.dateAxisY = dateAxisY;
      this.helpY = helpY;
    }

    private static PlotLayout empty() {
      return new PlotLayout(
          UiRect.EMPTY, UiRect.EMPTY, UiRect.EMPTY, UiRect.EMPTY, UiRect.EMPTY, 0f, 0f);
    }
  }

  private static final class StaticPaintLayoutV1 {
    private final GeometryV1 geometry;
    private final PriceChartContentV1 content;
    private final UiTheme theme;
    private final UiRect bounds;
    private UiRect quoteRow = UiRect.EMPTY;
    private UiRect metricRow = UiRect.EMPTY;
    private UiRect readoutRow = UiRect.EMPTY;
    private UiRect axisStrip = UiRect.EMPTY;
    private UiRect separatorRect = UiRect.EMPTY;
    private UiRect volumeDivider = UiRect.EMPTY;
    private UiRect indicatorDivider = UiRect.EMPTY;
    private UiRect latestDotOuter = UiRect.EMPTY;
    private UiRect latestDotInner = UiRect.EMPTY;
    private boolean flatHistoryVisible;
    private String flatHistoryText = "";
    private UiRect flatHistoryRect = UiRect.EMPTY;
    private List<OverlayLabelLayout> overlayLabels = Collections.emptyList();
    private List<UiRect> overlayLabelBounds = Collections.emptyList();
    private List<MarkerLayout> markerLayouts = Collections.emptyList();
    private List<UiRect> markerBounds = Collections.emptyList();
    private List<UiRect> labelObstacles = Collections.emptyList();
    private List<UiRect> tradeCandleObstacles = Collections.emptyList();
    private ShelfLayoutV1 shelf = ShelfLayoutV1.empty(UiRect.EMPTY);
    private List<TradePnlTagV1> tradePnlTags = Collections.emptyList();
    private List<UiRect> tradePnlTagBounds = Collections.emptyList();
    private UiRect latestTag = UiRect.EMPTY;
    private String latestPriceText = "";
    private UiRect latestPriceTextRect = UiRect.EMPTY;
    private float latestLineY;
    private float previousCloseY = Float.NaN;
    private List<UiRenderContext.LineSegment> previousCloseDash = Collections.emptyList();
    private String previousCloseText = "";
    private List<TickSeedV1> tickSeeds = Collections.emptyList();
    private UiRect latestDateTag = UiRect.EMPTY;
    private String latestDateText = "";
    private UiRect latestDateTextRect = UiRect.EMPTY;
    private List<DateLabelRenderV1> dateLabels = Collections.emptyList();
    private String helpText = "";
    private UiRect helpRect = UiRect.EMPTY;

    private StaticPaintLayoutV1(
        GeometryV1 geometry, PriceChartContentV1 content, UiTheme theme, UiRect bounds) {
      this.geometry = geometry;
      this.content = content;
      this.theme = theme;
      this.bounds = bounds;
    }
  }

  private static final class FramePaintLayoutV1 {
    private final StaticPaintLayoutV1 staticLayout;
    private final PriceChartContentV1.FrameV1 frame;
    private final UiTheme theme;
    private HeaderFrameLayoutV1 header = new HeaderFrameLayoutV1();
    private TextPartsLayoutV1 readout = TextPartsLayoutV1.empty();
    private PaneLegendLayoutV1 volumeLegend = PaneLegendLayoutV1.inactive();
    private PaneLegendLayoutV1 indicatorLegend = PaneLegendLayoutV1.inactive();
    private String cursorDateText = "";
    private float cursorDateWidth;

    private FramePaintLayoutV1(
        StaticPaintLayoutV1 staticLayout, PriceChartContentV1.FrameV1 frame, UiTheme theme) {
      this.staticLayout = staticLayout;
      this.frame = frame;
      this.theme = theme;
    }
  }

  private static final class HoverPaintLayoutV1 {
    private final StaticPaintLayoutV1 staticLayout;
    private final FramePaintLayoutV1 frameLayout;
    private final PriceChartContentV1.FrameV1 frame;
    private final int hoveredIndex;
    private final int hoverPane;
    private final long cursorPriceRaw;
    private final float cursorX;
    private final float cursorY;
    private final String hoveredTradeFillId;
    private final UiRect latestPriceTag;
    private final UiRect cursorPriceTag;
    private final String cursorPriceText;
    private final UiRect cursorPriceTextRect;
    private final float cursorLineY;
    private final UiRect previousCloseTag;
    private final UiRect previousCloseTextRect;
    private final List<TickPlacementV1> tickPlacements;
    private final List<UiRect> axisLabelBounds;
    private final boolean crosshairActive;
    private final List<UiRenderContext.LineSegment> crosshairVertical;
    private final List<UiRenderContext.LineSegment> crosshairHorizontal;
    private final UiRect volumeHighlight;
    private final UiRect cursorDateTag;
    private final UiRect cursorDateTextRect;
    private final TradeCardRenderV1 tradeCard;

    private HoverPaintLayoutV1(
        StaticPaintLayoutV1 staticLayout,
        FramePaintLayoutV1 frameLayout,
        PriceChartContentV1.FrameV1 frame,
        int hoveredIndex,
        int hoverPane,
        long cursorPriceRaw,
        float cursorX,
        float cursorY,
        String hoveredTradeFillId,
        UiRect latestPriceTag,
        UiRect cursorPriceTag,
        String cursorPriceText,
        UiRect cursorPriceTextRect,
        float cursorLineY,
        UiRect previousCloseTag,
        UiRect previousCloseTextRect,
        List<TickPlacementV1> tickPlacements,
        List<UiRect> axisLabelBounds,
        boolean crosshairActive,
        List<UiRenderContext.LineSegment> crosshairVertical,
        List<UiRenderContext.LineSegment> crosshairHorizontal,
        UiRect volumeHighlight,
        UiRect cursorDateTag,
        UiRect cursorDateTextRect,
        TradeCardRenderV1 tradeCard) {
      this.staticLayout = staticLayout;
      this.frameLayout = frameLayout;
      this.frame = frame;
      this.hoveredIndex = hoveredIndex;
      this.hoverPane = hoverPane;
      this.cursorPriceRaw = cursorPriceRaw;
      this.cursorX = cursorX;
      this.cursorY = cursorY;
      this.hoveredTradeFillId = hoveredTradeFillId;
      this.latestPriceTag = latestPriceTag;
      this.cursorPriceTag = cursorPriceTag;
      this.cursorPriceText = cursorPriceText;
      this.cursorPriceTextRect = cursorPriceTextRect;
      this.cursorLineY = cursorLineY;
      this.previousCloseTag = previousCloseTag;
      this.previousCloseTextRect = previousCloseTextRect;
      this.tickPlacements = tickPlacements;
      this.axisLabelBounds = axisLabelBounds;
      this.crosshairActive = crosshairActive;
      this.crosshairVertical = crosshairVertical;
      this.crosshairHorizontal = crosshairHorizontal;
      this.volumeHighlight = volumeHighlight;
      this.cursorDateTag = cursorDateTag;
      this.cursorDateTextRect = cursorDateTextRect;
      this.tradeCard = tradeCard;
    }
  }

  private static final class HeaderFrameLayoutV1 {
    private UiRect quoteValueRect = UiRect.EMPTY;
    private UiRect quoteChangeRect = UiRect.EMPTY;
    private UiRect quoteChangeTextRect = UiRect.EMPTY;
    private UiRect periodPill = UiRect.EMPTY;
    private UiRect periodTextRect = UiRect.EMPTY;
    private UiRect instrumentRect = UiRect.EMPTY;
    private String latestFitted = "";
    private String changeText = "";
    private String periodText = "";
    private String instrumentText = "";
    private int directionColor;
    private boolean hasChange;
    private boolean hasPeriod;
    private boolean hasInstrument;
    private int instrumentColor;
    private List<MetricCellLayoutV1> metricCells = Collections.emptyList();
    private List<UiRect> metricBounds = Collections.emptyList();
  }

  private static final class MetricCellLayoutV1 {
    private UiRect cell = UiRect.EMPTY;
    private UiRect labelRect = UiRect.EMPTY;
    private UiRect valueRect = UiRect.EMPTY;
    private String fittedLabel = "";
    private String fittedValue = "";
    private int valueColor;
    private boolean compact;
  }

  private static final class TextPartLayoutV1 {
    private final String text;
    private final UiRect bounds;
    private final String fontKey;
    private final int color;
    private final boolean emphasized;
    private final UiRect emphasizedBounds;

    private TextPartLayoutV1(
        String text, UiRect bounds, String fontKey, int color, boolean emphasized) {
      this.text = text;
      this.bounds = bounds;
      this.fontKey = fontKey;
      this.color = color;
      this.emphasized = emphasized;
      this.emphasizedBounds =
          emphasized
              ? UiRect.of(bounds.x() + 0.55f, bounds.y(), bounds.width(), bounds.height())
              : UiRect.EMPTY;
    }
  }

  private static final class TextPartsLayoutV1 {
    private final List<TextPartLayoutV1> parts;
    private final boolean drewAny;

    private TextPartsLayoutV1(List<TextPartLayoutV1> parts, boolean drewAny) {
      this.parts = parts;
      this.drewAny = drewAny;
    }

    private static TextPartsLayoutV1 empty() {
      return new TextPartsLayoutV1(Collections.emptyList(), false);
    }
  }

  private static final class PaneLegendLayoutV1 {
    private final boolean present;
    private final UiRect veil;
    private final TextPartsLayoutV1 paintedParts;
    private final boolean hasFallback;
    private final String fallbackText;
    private final UiRect fallbackRect;
    private final int fallbackColor;

    private PaneLegendLayoutV1(
        boolean present,
        UiRect veil,
        TextPartsLayoutV1 paintedParts,
        boolean hasFallback,
        String fallbackText,
        UiRect fallbackRect,
        int fallbackColor) {
      this.present = present;
      this.veil = veil;
      this.paintedParts = paintedParts;
      this.hasFallback = hasFallback;
      this.fallbackText = fallbackText;
      this.fallbackRect = fallbackRect;
      this.fallbackColor = fallbackColor;
    }

    private static PaneLegendLayoutV1 inactive() {
      return new PaneLegendLayoutV1(
          false, UiRect.EMPTY, TextPartsLayoutV1.empty(), false, "", UiRect.EMPTY, 0);
    }
  }

  private static final class ShelfLayoutV1 {
    private boolean present;
    private UiRect shelf = UiRect.EMPTY;
    private UiRect lane = UiRect.EMPTY;
    private UiRect topRule = UiRect.EMPTY;
    private UiRect bottomRule = UiRect.EMPTY;
    private UiRect axisDivider = UiRect.EMPTY;
    private UiRect laneDot = UiRect.EMPTY;
    private boolean laneLabelVisible;
    private String laneLabel = "";
    private UiRect laneLabelRect = UiRect.EMPTY;
    private String laneCount = "";
    private UiRect laneCountRect = UiRect.EMPTY;
    private boolean emptyLabelVisible;
    private String emptyLabel = "";
    private UiRect emptyLabelRect = UiRect.EMPTY;
    private List<TradePnlTagV1> tags = Collections.emptyList();
    private List<UiRect> bounds = Collections.emptyList();

    private ShelfLayoutV1(UiRect shelf) {
      this.shelf = shelf;
    }

    private static ShelfLayoutV1 empty(UiRect shelf) {
      return new ShelfLayoutV1(shelf);
    }
  }

  private static final class TickSeedV1 {
    private final int color;
    private final float targetY;
    private final boolean hasPercent;
    private final float priceWidth;
    private final String fittedPrice;
    private final String fittedPercent;

    private TickSeedV1(
        int color,
        float targetY,
        boolean hasPercent,
        float priceWidth,
        String fittedPrice,
        String fittedPercent) {
      this.color = color;
      this.targetY = targetY;
      this.hasPercent = hasPercent;
      this.priceWidth = priceWidth;
      this.fittedPrice = fittedPrice;
      this.fittedPercent = fittedPercent;
    }
  }

  private static final class TickPlacementV1 {
    private final TickSeedV1 seed;
    private final UiRect priceRect;
    private final UiRect percentRect;

    private TickPlacementV1(TickSeedV1 seed, UiRect priceRect, UiRect percentRect) {
      this.seed = seed;
      this.priceRect = priceRect;
      this.percentRect = percentRect;
    }
  }

  private static final class DateLabelRenderV1 {
    private final String text;
    private final UiRect rect;

    private DateLabelRenderV1(String text, UiRect rect) {
      this.text = text;
      this.rect = rect;
    }
  }

  private static final class CardLabeledValueLayoutV1 {
    private final String labelText;
    private final UiRect labelRect;
    private final String valueText;
    private final UiRect valueRect;
    private final int valueColor;
    private final String valueFont;
    private final boolean emphasized;
    private final UiRect emphasizedValueRect;

    private CardLabeledValueLayoutV1(
        String labelText,
        UiRect labelRect,
        String valueText,
        UiRect valueRect,
        int valueColor,
        String valueFont,
        boolean emphasized,
        UiRect emphasizedValueRect) {
      this.labelText = labelText;
      this.labelRect = labelRect;
      this.valueText = valueText;
      this.valueRect = valueRect;
      this.valueColor = valueColor;
      this.valueFont = valueFont;
      this.emphasized = emphasized;
      this.emphasizedValueRect = emphasizedValueRect;
    }
  }

  private static final class TradeCardRenderV1 {
    private final UiRect card;
    private final List<UiRenderContext.LineSegment> guide;
    private final UiRect dotOuter;
    private final UiRect dotInner;
    private final CardLabeledValueLayoutV1 pnlValue;
    private final boolean hasReturn;
    private final String returnText;
    private final UiRect returnTextRect;
    private final CardLabeledValueLayoutV1 holdingValue;
    private final UiRect divider;
    private final String pricesText;
    private final UiRect pricesRect;
    private final String datesText;
    private final UiRect datesRect;

    private TradeCardRenderV1(
        UiRect card,
        List<UiRenderContext.LineSegment> guide,
        UiRect dotOuter,
        UiRect dotInner,
        CardLabeledValueLayoutV1 pnlValue,
        boolean hasReturn,
        String returnText,
        UiRect returnTextRect,
        CardLabeledValueLayoutV1 holdingValue,
        UiRect divider,
        String pricesText,
        UiRect pricesRect,
        String datesText,
        UiRect datesRect) {
      this.card = card;
      this.guide = guide;
      this.dotOuter = dotOuter;
      this.dotInner = dotInner;
      this.pnlValue = pnlValue;
      this.hasReturn = hasReturn;
      this.returnText = returnText;
      this.returnTextRect = returnTextRect;
      this.holdingValue = holdingValue;
      this.divider = divider;
      this.pricesText = pricesText;
      this.pricesRect = pricesRect;
      this.datesText = datesText;
      this.datesRect = datesRect;
    }
  }

  private static final class OverlayLabelLayout {
    private final String text;
    private final float width;
    private final float targetY;
    private final float lineY;
    private final int argb;
    private float y;
    private UiRect rect = UiRect.EMPTY;
    private UiRect textRect = UiRect.EMPTY;
    private boolean connector;

    private OverlayLabelLayout(String text, float width, float targetY, float lineY, int argb) {
      this.text = text;
      this.width = width;
      this.targetY = targetY;
      this.lineY = lineY;
      this.y = targetY;
      this.argb = argb;
    }
  }

  private static final class OverlayLineV1 {
    private final PriceChartOverlayProjectionV1.Kind kind;
    private final long priceRaw;
    private final float y;
    private final int argb;
    private final List<UiRenderContext.LineSegment> segments;
    private final float width;
    private final float opacity;
    private final int count;

    private OverlayLineV1(
        PriceChartOverlayProjectionV1.Kind kind,
        long priceRaw,
        float y,
        int argb,
        List<UiRenderContext.LineSegment> segments,
        float width,
        float opacity,
        int count) {
      this.kind = kind;
      this.priceRaw = priceRaw;
      this.y = y;
      this.argb = argb;
      this.segments = segments;
      this.width = width;
      this.opacity = opacity;
      this.count = Math.max(1, count);
    }
  }

  private static final class OverlayGroupV1 {
    private final PriceChartOverlayProjectionV1.Kind kind;
    private final long priceRaw;
    private final float y;
    private final int argb;
    private final List<UiRenderContext.LineSegment> segments;
    private final float width;
    private final float opacity;
    private final Set<String> sourceIds = new LinkedHashSet<String>();

    private OverlayGroupV1(
        PriceChartOverlayProjectionV1.Kind kind,
        long priceRaw,
        float y,
        int argb,
        List<UiRenderContext.LineSegment> segments,
        float width,
        float opacity) {
      this.kind = kind;
      this.priceRaw = priceRaw;
      this.y = y;
      this.argb = argb;
      this.segments = segments;
      this.width = width;
      this.opacity = opacity;
    }
  }

  private static final class TradePnlTagV1 {
    private final PriceChartTradeSummaryV1.SummaryV1 summary;
    private final int candleIndex;
    private final String text;
    private final long realizedPnl;
    private final float width;
    private final float height;
    private final float desiredX;
    private float x;
    private float y;
    private UiRect rect = UiRect.EMPTY;
    private UiRect accentRect = UiRect.EMPTY;
    private UiRect textRect = UiRect.EMPTY;
    private String fittedText = "";
    private float anchorX = Float.NaN;
    private boolean connector;

    private TradePnlTagV1(
        PriceChartTradeSummaryV1.SummaryV1 summary,
        int candleIndex,
        String text,
        long realizedPnl,
        float width,
        float height,
        float desiredX) {
      this.summary = summary;
      this.candleIndex = candleIndex;
      this.text = text;
      this.realizedPnl = realizedPnl;
      this.width = width;
      this.height = height;
      this.desiredX = desiredX;
      this.x = desiredX;
    }
  }

  private static final class TradeMarkerV1 {
    private final float x;
    private final float y;
    private final String code;
    private final int argb;

    private TradeMarkerV1(float x, float y, String code, int argb) {
      this.x = x;
      this.y = y;
      this.code = code;
      this.argb = argb;
    }
  }

  private static final class IndicatorSegmentV1 {
    private final int seriesIndex;
    private final UiRenderContext.LineSegment segment;

    private IndicatorSegmentV1(int seriesIndex, UiRenderContext.LineSegment segment) {
      this.seriesIndex = seriesIndex;
      this.segment = segment;
    }
  }

  private static final class MarkerLayout {
    private final TradeMarkerV1 marker;
    private final float x;
    private float y;
    private final float width;
    private final float height;
    private UiRect capsule = UiRect.EMPTY;
    private UiRect anchorOuter = UiRect.EMPTY;
    private UiRect anchorInner = UiRect.EMPTY;
    private UiRect textRect = UiRect.EMPTY;
    private String fittedCode = "";
    private float edgeX;
    private float edgeY;

    private MarkerLayout(TradeMarkerV1 marker, float x, float y, float width, float height) {
      this.marker = marker;
      this.x = x;
      this.y = y;
      this.width = width;
      this.height = height;
    }
  }

  private static final class GeometryV1 {
    private final PlotLayout layout;
    private final PriceChartRenderSeriesV1 geometrySeries;
    private final PriceChartPriceViewportV1.RangeV1 geometryPriceRange;
    private final List<PriceChartProjectedSeriesV1.CandleV1> geometryVisible;
    private final long geometryActivityTotal;
    private final boolean geometryActivityAvailable;
    private final List<UiRect> gridRects;
    private final List<UiRenderContext.LineSegment> upWicks;
    private final List<UiRenderContext.LineSegment> downWicks;
    private final List<UiRenderContext.LineSegment> neutralWicks;
    private final List<UiRect> upBodies;
    private final List<UiRect> downBodies;
    private final List<UiRect> neutralBodies;
    private final List<UiRenderContext.LineSegment> priceLine;
    private final List<UiRenderContext.LineSegment> ma5;
    private final List<UiRenderContext.LineSegment> ma10;
    private final List<UiRenderContext.LineSegment> ma20;
    private final List<UiRect> upVolumes;
    private final List<UiRect> downVolumes;
    private final List<UiRect> neutralVolumes;
    private final List<UiRect> volumeBase;
    private final List<UiRect> volumeBars;
    private final List<UiRenderContext.LineSegment> volumeMa5;
    private final List<UiRenderContext.LineSegment> volumeMa10;
    private final long latestRaw;
    private final float latestY;
    private final int latestColor;
    private final boolean latestVisible;
    private final List<UiRect> indicatorGrid;
    private final List<UiRect> indicatorUpBars;
    private final List<UiRect> indicatorDownBars;
    private final List<OverlayLineV1> overlayLines;
    private final List<TradeMarkerV1> markers;
    private final List<UiRenderContext.LineSegment> eventUp;
    private final List<UiRenderContext.LineSegment> eventDown;
    private final List<UiRenderContext.LineSegment> eventNeutral;
    private final List<UiRenderContext.LineSegment> indicatorLine1;
    private final List<UiRenderContext.LineSegment> indicatorLine2;
    private final List<UiRenderContext.LineSegment> indicatorLine3;

    private GeometryV1(
        PlotLayout layout,
        PriceChartRenderSeriesV1 geometrySeries,
        PriceChartPriceViewportV1.RangeV1 geometryPriceRange,
        List<PriceChartProjectedSeriesV1.CandleV1> geometryVisible,
        long geometryActivityTotal,
        boolean geometryActivityAvailable,
        List<UiRect> gridRects,
        List<UiRenderContext.LineSegment> upWicks,
        List<UiRenderContext.LineSegment> downWicks,
        List<UiRenderContext.LineSegment> neutralWicks,
        List<UiRect> upBodies,
        List<UiRect> downBodies,
        List<UiRect> neutralBodies,
        List<UiRenderContext.LineSegment> priceLine,
        List<UiRenderContext.LineSegment> ma5,
        List<UiRenderContext.LineSegment> ma10,
        List<UiRenderContext.LineSegment> ma20,
        List<UiRect> upVolumes,
        List<UiRect> downVolumes,
        List<UiRect> neutralVolumes,
        List<UiRect> volumeBase,
        List<UiRect> indicatorGrid,
        List<UiRect> indicatorUpBars,
        List<UiRect> indicatorDownBars,
        List<IndicatorSegmentV1> indicatorLines,
        List<OverlayLineV1> overlayLines,
        List<TradeMarkerV1> markers,
        List<UiRenderContext.LineSegment> eventUp,
        List<UiRenderContext.LineSegment> eventDown,
        List<UiRenderContext.LineSegment> eventNeutral) {
      this(
          layout,
          geometrySeries,
          geometryPriceRange,
          geometryVisible,
          geometryActivityTotal,
          geometryActivityAvailable,
          gridRects,
          upWicks,
          downWicks,
          neutralWicks,
          upBodies,
          downBodies,
          neutralBodies,
          priceLine,
          ma5,
          ma10,
          ma20,
          upVolumes,
          downVolumes,
          neutralVolumes,
          volumeBase,
          Collections.<UiRect>emptyList(),
          Collections.<UiRenderContext.LineSegment>emptyList(),
          Collections.<UiRenderContext.LineSegment>emptyList(),
          0L,
          0f,
          0,
          false,
          indicatorGrid,
          indicatorUpBars,
          indicatorDownBars,
          indicatorLines,
          overlayLines,
          markers,
          eventUp,
          eventDown,
          eventNeutral);
    }

    private GeometryV1(
        PlotLayout layout,
        PriceChartRenderSeriesV1 geometrySeries,
        PriceChartPriceViewportV1.RangeV1 geometryPriceRange,
        List<PriceChartProjectedSeriesV1.CandleV1> geometryVisible,
        long geometryActivityTotal,
        boolean geometryActivityAvailable,
        List<UiRect> gridRects,
        List<UiRenderContext.LineSegment> upWicks,
        List<UiRenderContext.LineSegment> downWicks,
        List<UiRenderContext.LineSegment> neutralWicks,
        List<UiRect> upBodies,
        List<UiRect> downBodies,
        List<UiRect> neutralBodies,
        List<UiRenderContext.LineSegment> priceLine,
        List<UiRenderContext.LineSegment> ma5,
        List<UiRenderContext.LineSegment> ma10,
        List<UiRenderContext.LineSegment> ma20,
        List<UiRect> upVolumes,
        List<UiRect> downVolumes,
        List<UiRect> neutralVolumes,
        List<UiRect> volumeBase,
        List<UiRect> volumeBars,
        List<UiRenderContext.LineSegment> volumeMa5,
        List<UiRenderContext.LineSegment> volumeMa10,
        long latestRaw,
        float latestY,
        int latestColor,
        boolean latestVisible,
        List<UiRect> indicatorGrid,
        List<UiRect> indicatorUpBars,
        List<UiRect> indicatorDownBars,
        List<IndicatorSegmentV1> indicatorLines,
        List<OverlayLineV1> overlayLines,
        List<TradeMarkerV1> markers,
        List<UiRenderContext.LineSegment> eventUp,
        List<UiRenderContext.LineSegment> eventDown,
        List<UiRenderContext.LineSegment> eventNeutral) {
      this.layout = layout;
      this.geometrySeries = geometrySeries;
      this.geometryPriceRange = geometryPriceRange;
      this.geometryVisible = Collections.unmodifiableList(new ArrayList<>(geometryVisible));
      this.geometryActivityTotal = geometryActivityTotal;
      this.geometryActivityAvailable = geometryActivityAvailable;
      this.gridRects = Collections.unmodifiableList(gridRects);
      this.upWicks = Collections.unmodifiableList(upWicks);
      this.downWicks = Collections.unmodifiableList(downWicks);
      this.neutralWicks = Collections.unmodifiableList(neutralWicks);
      this.upBodies = Collections.unmodifiableList(upBodies);
      this.downBodies = Collections.unmodifiableList(downBodies);
      this.neutralBodies = Collections.unmodifiableList(neutralBodies);
      this.priceLine = Collections.unmodifiableList(priceLine);
      this.ma5 = Collections.unmodifiableList(ma5);
      this.ma10 = Collections.unmodifiableList(ma10);
      this.ma20 = Collections.unmodifiableList(ma20);
      this.upVolumes = Collections.unmodifiableList(upVolumes);
      this.downVolumes = Collections.unmodifiableList(downVolumes);
      this.neutralVolumes = Collections.unmodifiableList(neutralVolumes);
      this.volumeBase = Collections.unmodifiableList(volumeBase);
      this.volumeBars = Collections.unmodifiableList(volumeBars);
      this.volumeMa5 = Collections.unmodifiableList(volumeMa5);
      this.volumeMa10 = Collections.unmodifiableList(volumeMa10);
      this.latestRaw = latestRaw;
      this.latestY = latestY;
      this.latestColor = latestColor;
      this.latestVisible = latestVisible;
      this.indicatorGrid = Collections.unmodifiableList(indicatorGrid);
      this.indicatorUpBars = Collections.unmodifiableList(indicatorUpBars);
      this.indicatorDownBars = Collections.unmodifiableList(indicatorDownBars);
      this.overlayLines = Collections.unmodifiableList(overlayLines);
      this.markers = Collections.unmodifiableList(markers);
      this.eventUp = Collections.unmodifiableList(eventUp);
      this.eventDown = Collections.unmodifiableList(eventDown);
      this.eventNeutral = Collections.unmodifiableList(eventNeutral);
      List<UiRenderContext.LineSegment> line1 = new ArrayList<UiRenderContext.LineSegment>();
      List<UiRenderContext.LineSegment> line2 = new ArrayList<UiRenderContext.LineSegment>();
      List<UiRenderContext.LineSegment> line3 = new ArrayList<UiRenderContext.LineSegment>();
      for (IndicatorSegmentV1 indicatorLine : indicatorLines) {
        UiRenderContext.LineSegment segment = indicatorLine.segment;
        if (indicatorLine.seriesIndex == 0) {
          line1.add(segment);
        } else if (indicatorLine.seriesIndex == 1) {
          line2.add(segment);
        } else {
          line3.add(segment);
        }
      }
      indicatorLine1 = Collections.unmodifiableList(line1);
      indicatorLine2 = Collections.unmodifiableList(line2);
      indicatorLine3 = Collections.unmodifiableList(line3);
    }

    private static GeometryV1 empty(PlotLayout layout) {
      return new GeometryV1(
          layout,
          null,
          null,
          Collections.emptyList(),
          0L,
          false,
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList(),
          Collections.emptyList());
    }
  }

  private static final class FrameBuilder {
    private PriceChartViewportV1 viewport;
    private PriceChartPriceViewportV1.RangeV1 priceRange;
    private List<PriceChartProjectedSeriesV1.CandleV1> allCandles;
    private PriceChartRenderSeriesV1 renderSeries;
    private PriceChartProjectedSeriesV1.CandleV1 headerCandle;
    private long open;
    private long high;
    private long low;
    private long close;
    private int hoveredIndex;
    private long cursorPriceRaw;
    private long activityTotal;
    private boolean activityAvailable;
    private OptionalLong volumeMovingAverage5Units = OptionalLong.empty();
    private OptionalLong volumeMovingAverage10Units = OptionalLong.empty();
    private PriceChartIndicatorV1 indicator;

    private FrameBuilder viewport(PriceChartViewportV1 value) {
      viewport = value;
      return this;
    }

    private FrameBuilder priceRange(PriceChartPriceViewportV1.RangeV1 value) {
      priceRange = value;
      return this;
    }

    private FrameBuilder allCandles(List<PriceChartProjectedSeriesV1.CandleV1> value) {
      allCandles = value;
      return this;
    }

    private FrameBuilder renderSeries(PriceChartRenderSeriesV1 value) {
      renderSeries = value;
      return this;
    }

    private FrameBuilder headerCandle(PriceChartProjectedSeriesV1.CandleV1 value) {
      headerCandle = value;
      return this;
    }

    private FrameBuilder headerOhlc(
        long openValue, long highValue, long lowValue, long closeValue) {
      open = openValue;
      high = highValue;
      low = lowValue;
      close = closeValue;
      return this;
    }

    private FrameBuilder hoveredIndex(int value) {
      hoveredIndex = value;
      return this;
    }

    private FrameBuilder cursorPriceRaw(long value) {
      cursorPriceRaw = value;
      return this;
    }

    private FrameBuilder activity(long total, boolean available) {
      activityTotal = total;
      activityAvailable = available;
      return this;
    }

    private FrameBuilder volumeMovingAverages(OptionalLong five, OptionalLong ten) {
      volumeMovingAverage5Units = five;
      volumeMovingAverage10Units = ten;
      return this;
    }

    private FrameBuilder indicator(PriceChartIndicatorV1 value) {
      indicator = value;
      return this;
    }

    private PriceChartContentV1.FrameV1 build() {
      return new PriceChartContentV1.FrameV1(
          viewport,
          priceRange,
          allCandles,
          renderSeries,
          headerCandle,
          open,
          high,
          low,
          close,
          hoveredIndex,
          cursorPriceRaw,
          activityTotal,
          activityAvailable,
          volumeMovingAverage5Units,
          volumeMovingAverage10Units,
          indicator);
    }
  }
}
