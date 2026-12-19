/*
 * 职责：把不可变 PriceChartContentV1 绘制为共享 retained K 线，并处理 hover、拖动、双轴缩放与局部重绘。
 * 输入/输出：内容规格和画面指针/滚轮输出主图、副图、坐标轴、覆盖层、十字光标及视口回调。
 * 不变量：主图/成交量/指标共享同一横向窗口；所有几何受成对裁剪约束；拖动与滚轮不重建工具树。
 * 边界：不读取游戏对象、运行时或正式存档，不格式化业务单位，不直接调用 GL/Java2D。
 * 失败语义：空蜡烛不编排坐标；非法视口由纯模型校正；指针超出主图时不触发缩放或拖动。
 * 已知限制：真实 BMFont 字形、DPI、GL 裁剪和点击手感仍需玩家主动实机确认。
 * 最近修改：2026-12-19。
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

/** 运行时和 Java2D 预览共同消费的 retained K 线画布。 */
public final class PriceChartCanvasV1 extends UiNode {
  private static final int AXIS_WIDTH_WIDE = 120;
  private static final int AXIS_WIDTH_COMPACT = 106;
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
  private static final int TRADE_PNL_MAX_WIDTH = 96;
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
    GeometryV1 current = geometry;
    PriceChartContentV1.FrameV1 currentFrame = frame;
    paintCanvasChrome(context, palette);
    paintHeader(context, palette, currentFrame);

    context.pushClip(plotLayout.primary);
    try {
      paintPrimaryGrid(context, palette, current);
      paintSeries(context, palette, current);
      paintEventMarkers(context, palette, current);
    } finally {
      context.popClip();
    }
    paintIndicatorsAndVolume(context, palette, current, currentFrame);
    paintCrosshair(context, palette, currentFrame);
    paintPriceAxis(context, palette, current, currentFrame);
    paintTradePnlShelf(context, palette, currentFrame);
    if (plotLayout.primary.isPositive()) {
      context.pushClip(plotLayout.primary);
      try {
        paintTradeCard(context, palette, current, currentFrame);
      } finally {
        context.popClip();
      }
    }
    paintAxisAndLegend(context, palette, currentFrame, current);
  }

  private void paintHeader(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      PriceChartContentV1.FrameV1 currentFrame) {
    UiRect area = bounds();
    UiRect quoteRow =
        UiRect.of(
            area.x() + 4f,
            area.y() + QUOTE_ROW_Y,
            Math.max(1f, area.width() - 8f),
            QUOTE_ROW_HEIGHT);
    paintQuoteRow(context, palette, currentFrame, quoteRow);
    UiRect metricRow =
        UiRect.of(quoteRow.x(), area.y() + METRIC_ROW_Y, quoteRow.width(), METRIC_ROW_HEIGHT);
    headerMetricBounds = paintMetricBlocks(context, palette, currentFrame, metricRow);
    UiRect readoutRow =
        UiRect.of(
            plotLayout.primary.x(),
            area.y() + READOUT_ROW_Y,
            plotLayout.primary.width(),
            READOUT_ROW_HEIGHT);
    paintReadoutRow(context, palette, currentFrame, readoutRow);
    if (currentFrame.renderSeries().minimumRaw() == currentFrame.renderSeries().maximumRaw()
        && !content.flatHistoryMessage().isEmpty()
        && plotLayout.primary.height() >= 42f) {
      String notice =
          fitLine(
              context,
              content.flatHistoryMessage(),
              BODY_FONT,
              Math.max(1f, plotLayout.primary.width() - 24f));
      context.drawText(
          notice,
          UiRect.of(
              plotLayout.primary.x() + 12f,
              plotLayout.primary.y() + 8f,
              Math.max(1f, plotLayout.primary.width() - 24f),
              16f),
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.LEFT);
    }
  }

  private void paintQuoteRow(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      PriceChartContentV1.FrameV1 currentFrame,
      UiRect row) {
    PriceChartContentV1.CopyV1 copy = content.copy();
    UiTheme.Colors colors = context.theme().colors();
    String latest = copy.priceLabel(currentFrame.headerClose());
    String change = copy.axisPercentLabel(currentFrame.headerOpen(), currentFrame.headerClose());
    float latestWidth = context.textWidth(latest, UI_FONT);
    float changeWidth = change.isEmpty() ? 0f : context.textWidth(change, BODY_FONT);
    float pillWidth = change.isEmpty() ? 0f : changeWidth + 12f;
    float pillX = row.right() - pillWidth;
    float latestRight = pillWidth > 0f ? pillX - 8f : row.right();
    String latestFitted = fitLine(context, latest, UI_FONT, Math.max(1f, latestRight - row.x()));
    float fittedLatestWidth = context.textWidth(latestFitted, UI_FONT);
    float latestX = Math.max(row.x(), latestRight - fittedLatestWidth);
    float rightStart = latestX;
    int direction = Long.compare(currentFrame.headerClose(), currentFrame.headerOpen());
    int directionColor =
        direction > 0 ? palette.up() : direction < 0 ? palette.down() : palette.muted();
    quoteValueBounds =
        UiRect.of(
            latestX,
            row.y(),
            Math.max(1f, Math.min(latestWidth, latestRight - latestX)),
            row.height());
    context.drawText(
        latestFitted, quoteValueBounds, UI_FONT, directionColor, 1f, UiTextAlignment.RIGHT);
    if (pillWidth > 0f) {
      UiRect pill = UiRect.of(pillX, row.y() + 4f, pillWidth, row.height() - 8f);
      quoteChangeBounds = pill;
      context.fillRounded(pill, 6f, directionColor, 0.14f);
      context.drawText(
          change,
          UiRect.of(pill.x() + 6f, pill.y(), Math.max(1f, pill.width() - 12f), pill.height()),
          BODY_FONT,
          directionColor,
          1f,
          UiTextAlignment.CENTER);
    } else {
      quoteChangeBounds = UiRect.EMPTY;
    }
    float leftRight = Math.max(row.x(), rightStart - 10f);
    String period = copy.periodLabel();
    float periodWidth =
        period.isEmpty()
            ? 0f
            : Math.min(
                leftRight - row.x(), Math.max(34f, context.textWidth(period, BODY_FONT) + 12f));
    if (periodWidth > 0f) {
      UiRect periodPill =
          UiRect.of(leftRight - periodWidth, row.y() + 4f, periodWidth, row.height() - 8f);
      context.fillRounded(periodPill, 6f, colors.rail(), 0.96f);
      context.drawText(
          fitLine(context, period, BODY_FONT, Math.max(1f, periodPill.width() - 8f)),
          UiRect.of(
              periodPill.x() + 4f,
              periodPill.y(),
              Math.max(1f, periodPill.width() - 8f),
              periodPill.height()),
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.CENTER);
      leftRight = periodPill.x() - 7f;
    }
    String instrument = copy.instrumentName();
    if (!instrument.isEmpty() && leftRight > row.x() + 4f) {
      String fitted = fitLine(context, instrument, UI_FONT, Math.max(1f, leftRight - row.x()));
      if (!fitted.isEmpty()) {
        context.drawText(
            fitted,
            UiRect.of(row.x(), row.y(), leftRight - row.x(), row.height()),
            UI_FONT,
            colors.text(),
            1f,
            UiTextAlignment.LEFT);
      }
    }
  }

  private List<UiRect> paintMetricBlocks(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      PriceChartContentV1.FrameV1 currentFrame,
      UiRect row) {
    PriceChartContentV1.CopyV1 copy = content.copy();
    UiTheme.Colors colors = context.theme().colors();
    int direction = Long.compare(currentFrame.headerClose(), currentFrame.headerOpen());
    int directionColor =
        direction > 0 ? palette.up() : direction < 0 ? palette.down() : palette.text();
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
      directionColor,
      currentFrame.headerCandle().volumeUnits() > 0L ? palette.info() : palette.muted()
    };
    float gap = 4f;
    float cellWidth = Math.max(1f, (row.width() - gap * (labels.length - 1)) / labels.length);
    List<UiRect> result = new ArrayList<UiRect>(labels.length);
    for (int index = 0; index < labels.length; index++) {
      UiRect cell =
          UiRect.of(
              row.x() + index * (cellWidth + gap), row.y(), Math.max(1f, cellWidth), row.height());
      result.add(cell);
      context.fillRounded(cell, 5f, colors.surfaceAlternate(), 0.74f);
      context.strokeRounded(cell, 5f, colors.border(), 1f, 0.22f);
      context.pushClip(cell);
      try {
        String label = labels[index] == null ? "" : labels[index];
        String value = values[index] == null ? "" : values[index];
        if (cell.width() < 62f) {
          context.drawText(
              fitLine(context, value, UI_FONT, Math.max(1f, cell.width() - 8f)),
              UiRect.of(cell.x() + 4f, cell.y(), Math.max(1f, cell.width() - 8f), cell.height()),
              UI_FONT,
              valueColors[index],
              1f,
              UiTextAlignment.CENTER);
          continue;
        }
        float labelWidth = Math.min(30f, Math.max(12f, context.textWidth(label, BODY_FONT)));
        context.drawText(
            fitLine(context, label, BODY_FONT, labelWidth),
            UiRect.of(cell.x() + 5f, cell.y(), labelWidth, cell.height()),
            BODY_FONT,
            palette.muted(),
            0.90f,
            UiTextAlignment.LEFT);
        float valueX = cell.x() + 5f + labelWidth + 4f;
        float valueWidth = Math.max(1f, cell.right() - 5f - valueX);
        context.drawText(
            fitLine(context, value, UI_FONT, valueWidth),
            UiRect.of(valueX, cell.y(), valueWidth, cell.height()),
            UI_FONT,
            valueColors[index],
            1f,
            UiTextAlignment.RIGHT);
      } finally {
        context.popClip();
      }
    }
    return Collections.unmodifiableList(result);
  }

  private void paintReadoutRow(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      PriceChartContentV1.FrameV1 currentFrame,
      UiRect row) {
    PriceChartContentV1.CopyV1 copy = content.copy();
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
    List<PriceChartContentV1.LabelPartV1> readout = copy.readoutParts(currentFrame);
    if (readout != null) {
      appendParts(parts, readout);
    } else if (copy.readout(currentFrame) != null) {
      parts.add(
          new PriceChartContentV1.LabelPartV1(
              copy.readout(currentFrame), PriceChartContentV1.ToneV1.MUTED));
    }
    List<PriceChartContentV1.LabelPartV1> indicator = copy.indicatorLegendParts(currentFrame);
    if (indicator != null && !indicator.isEmpty()) {
      parts.add(new PriceChartContentV1.LabelPartV1("   ", PriceChartContentV1.ToneV1.MUTED));
      appendParts(parts, indicator);
    } else {
      String indicatorText = copy.indicatorLegend(currentFrame);
      if (indicatorText != null && !indicatorText.isEmpty()) {
        parts.add(new PriceChartContentV1.LabelPartV1("   ", PriceChartContentV1.ToneV1.MUTED));
        parts.add(
            new PriceChartContentV1.LabelPartV1(indicatorText, PriceChartContentV1.ToneV1.INFO));
      }
    }
    paintParts(context, parts, row, BODY_FONT, palette.muted());
  }

  private static void appendParts(
      List<PriceChartContentV1.LabelPartV1> target, List<PriceChartContentV1.LabelPartV1> source) {
    for (PriceChartContentV1.LabelPartV1 part : source) {
      if (part != null) {
        target.add(part);
      }
    }
  }

  /** 按分段语义色从左到右绘制抬头；超宽时对最后一段做省略，不重叠右侧内容。 */
  private static boolean paintParts(
      UiRenderContext context,
      List<PriceChartContentV1.LabelPartV1> parts,
      UiRect row,
      String fontKey,
      int fallbackColor) {
    if (parts == null || parts.isEmpty() || !row.isPositive()) {
      return false;
    }
    float cursor = row.x();
    boolean drewAny = false;
    for (PriceChartContentV1.LabelPartV1 part : parts) {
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
        drawTextPart(
            context,
            text,
            UiRect.of(cursor, row.y(), Math.max(1f, width), row.height()),
            partFont,
            color,
            part.emphasized());
        cursor += width;
        drewAny = true;
      } else {
        String fitted = fitLine(context, text, partFont, remaining);
        if (!fitted.isEmpty()) {
          drawTextPart(
              context,
              fitted,
              UiRect.of(cursor, row.y(), Math.max(1f, Math.min(remaining, width)), row.height()),
              partFont,
              color,
              part.emphasized());
          drewAny = true;
        }
        break;
      }
    }
    return drewAny;
  }

  private static void drawTextPart(
      UiRenderContext context,
      String text,
      UiRect bounds,
      String fontKey,
      int color,
      boolean emphasized) {
    context.drawText(text, bounds, fontKey, color, 1f, UiTextAlignment.LEFT);
    if (emphasized) {
      context.drawText(
          text,
          UiRect.of(bounds.x() + 0.55f, bounds.y(), bounds.width(), bounds.height()),
          fontKey,
          color,
          1f,
          UiTextAlignment.LEFT);
    }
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

  private void paintCanvasChrome(UiRenderContext context, PriceChartContentV1.PaletteV1 palette) {
    UiRect primary = plotLayout.primary;
    UiRect axis = plotLayout.axis;
    if (!primary.isPositive()) {
      return;
    }
    // 右轴独立价格栏底色：比主图略深一层的扁平浅灰条，避免刻度与价签直接浮在透明底上。
    UiRect axisStrip =
        UiRect.of(axis.x() + 2f, primary.y(), Math.max(1f, axis.width() - 4f), primary.height());
    context.fillRounded(axisStrip, 6f, context.theme().colors().rail(), 0.96f);
    context.strokeRounded(axisStrip, 6f, palette.grid(), 1f, 0.90f);
    float separatorX = Math.max(primary.right(), axis.x() - 5f);
    float top = primary.y();
    float height = primary.height();
    context.fill(UiRect.of(separatorX, top, 1f, height), palette.grid(), 0.24f);
    if (plotLayout.volume.isPositive()) {
      context.fill(
          UiRect.of(plotLayout.volume.x(), plotLayout.volume.y(), plotLayout.volume.width(), 1f),
          palette.grid(),
          0.90f);
    }
    if (plotLayout.indicator.isPositive()) {
      context.fill(
          UiRect.of(
              plotLayout.indicator.x(), plotLayout.indicator.y(), plotLayout.indicator.width(), 1f),
          palette.grid(),
          0.90f);
    }
  }

  private void paintPrimaryGrid(
      UiRenderContext context, PriceChartContentV1.PaletteV1 palette, GeometryV1 current) {
    context.fillBatch(current.gridRects, palette.grid(), 0.34f);
  }

  private void paintSeries(
      UiRenderContext context, PriceChartContentV1.PaletteV1 palette, GeometryV1 current) {
    context.drawLines(current.neutralWicks, palette.accent(), 1f, 0.88f);
    context.drawLines(current.upWicks, palette.up(), 1f, 0.92f);
    context.drawLines(current.downWicks, palette.down(), 1f, 0.92f);
    context.fillBatch(current.neutralBodies, palette.accent(), 0.84f);
    context.fillBatch(current.downBodies, palette.down(), 0.92f);
    // 上涨蜡烛空心描边、下跌蜡烛实心填充；过矮的空心体会退化成细填充以免消失。
    for (UiRect body : current.upBodies) {
      if (body.height() < 2.4f) {
        context.fill(body, palette.up(), 0.94f);
      } else {
        context.stroke(body, palette.up(), 1.15f, 0.96f);
      }
    }
    if (current.latestVisible) {
      float dotSize = 5.6f;
      float dotY =
          clamp(
              current.latestY - dotSize * 0.5f,
              current.layout.primary.y(),
              current.layout.primary.bottom() - dotSize);
      UiRect dot = UiRect.of(current.layout.primary.right() - dotSize - 1f, dotY, dotSize, dotSize);
      context.fillRounded(dot, dotSize * 0.5f, current.latestColor, 0.96f);
      float inner = dotSize * 0.42f;
      context.fillRounded(
          UiRect.of(
              dot.x() + (dotSize - inner) * 0.5f, dot.y() + (dotSize - inner) * 0.5f, inner, inner),
          inner * 0.5f,
          0xffffffff,
          0.90f);
    }
    context.drawLines(current.priceLine, palette.accent(), 2f, 0.98f);
    context.drawLines(current.ma5, palette.ma5(), 1.4f, 0.94f);
    context.drawLines(current.ma10, palette.ma10(), 1.4f, 0.94f);
    context.drawLines(current.ma20, palette.ma20(), 1.4f, 0.94f);
    paintOverlayLines(context, palette, current);
  }

  private void paintOverlayLines(
      UiRenderContext context, PriceChartContentV1.PaletteV1 palette, GeometryV1 current) {
    for (OverlayLineV1 overlay : current.overlayLines) {
      List<UiRenderContext.LineSegment> segments = overlay.segments;
      if (segments.isEmpty()) {
        continue;
      }
      context.drawLines(segments, overlay.argb, overlay.width, overlay.opacity);
    }
    paintOverlayLabels(context, palette, current);
    paintTradeMarkers(context, palette, current);
  }

  private void paintOverlayLabels(
      UiRenderContext context, PriceChartContentV1.PaletteV1 palette, GeometryV1 current) {
    if (current.overlayLines.isEmpty()) {
      overlayLabelBounds = Collections.emptyList();
      return;
    }
    List<OverlayLabelLayout> labels = new ArrayList<OverlayLabelLayout>();
    for (OverlayLineV1 overlay : current.overlayLines) {
      String text = content.copy().overlayLabel(overlay.kind, overlay.priceRaw, overlay.count);
      if (text == null || text.trim().isEmpty()) {
        continue;
      }
      float availableWidth = Math.max(28f, current.layout.primary.width() - 8f);
      String fitted = fitLine(context, text, BODY_FONT, Math.max(20f, availableWidth - 12f));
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
    for (OverlayLabelLayout label : labels) {
      label.y = Math.max(label.targetY, nextY);
      nextY = label.y + OVERLAY_LABEL_HEIGHT + OVERLAY_LABEL_GAP;
    }
    if (!labels.isEmpty() && labels.get(labels.size() - 1).y > maximumY) {
      float shift = labels.get(labels.size() - 1).y - maximumY;
      for (OverlayLabelLayout label : labels) {
        label.y -= shift;
      }
      for (int index = labels.size() - 2; index >= 0; index--) {
        float ceiling = labels.get(index + 1).y - OVERLAY_LABEL_HEIGHT - OVERLAY_LABEL_GAP;
        if (labels.get(index).y > ceiling) {
          labels.get(index).y = ceiling;
        }
      }
      if (labels.get(0).y < minimumY) {
        float push = minimumY - labels.get(0).y;
        for (OverlayLabelLayout label : labels) {
          label.y = Math.min(maximumY, label.y + push);
        }
      }
    }
    List<UiRect> laidOut = new ArrayList<UiRect>(labels.size());
    UiTheme.Colors colors = context.theme().colors();
    for (OverlayLabelLayout label : labels) {
      float x = current.layout.primary.right() - 4f - label.width;
      UiRect rect = UiRect.of(x, label.y, label.width, OVERLAY_LABEL_HEIGHT);
      laidOut.add(rect);
      if (Math.abs(label.y + OVERLAY_LABEL_HEIGHT * 0.5f - label.lineY) > 1f) {
        context.drawLine(
            current.layout.primary.right() - 2f,
            label.lineY,
            current.layout.primary.right() - 4f,
            label.y + OVERLAY_LABEL_HEIGHT * 0.5f,
            label.argb,
            1f,
            0.8f);
      }
      context.fillRounded(rect, 8f, colors.surface(), 0.94f);
      context.strokeRounded(rect, 8f, label.argb, 1f, 0.72f);
      context.drawText(
          label.text,
          UiRect.of(rect.x() + 6f, rect.y(), Math.max(1f, rect.width() - 12f), rect.height()),
          BODY_FONT,
          label.argb,
          1f,
          UiTextAlignment.RIGHT);
    }
    overlayLabelBounds = Collections.unmodifiableList(laidOut);
  }

  private void paintTradeMarkers(
      UiRenderContext context, PriceChartContentV1.PaletteV1 palette, GeometryV1 current) {
    if (current.markers.isEmpty()) {
      markerBounds = Collections.emptyList();
      return;
    }
    UiRect primary = current.layout.primary;
    List<MarkerLayout> layouts = new ArrayList<MarkerLayout>(current.markers.size());
    int background = context.theme().colors().background();
    for (TradeMarkerV1 marker : current.markers) {
      float width =
          Math.min(48f, Math.max(MARKER_OUTER, context.textWidth(marker.code, UI_FONT) + 12f));
      float height = 16f;
      float x = clamp(marker.x - width * 0.5f, primary.x() + 2f, primary.right() - width - 2f);
      float y = clamp(marker.y - height - 6f, primary.y() + 2f, primary.bottom() - height - 2f);
      layouts.add(new MarkerLayout(marker, x, y, width, height));
    }
    layouts.sort((left, right) -> Float.compare(left.y, right.y));
    List<UiRect> occupied = new ArrayList<UiRect>(overlayLabelBounds);
    float minY = primary.y() + 2f;
    float maxY = Math.max(minY, primary.bottom() - 18f);
    for (MarkerLayout layout : layouts) {
      UiRect placed =
          placeAlongY(
              layout.x, clamp(layout.y, minY, maxY), layout.width, 16f, minY, maxY, occupied, 2f);
      layout.y = placed.y();
      occupied.add(placed);
    }
    List<UiRect> boundsList = new ArrayList<UiRect>(layouts.size());
    for (MarkerLayout layout : layouts) {
      TradeMarkerV1 marker = layout.marker;
      UiRect capsule = UiRect.of(layout.x, layout.y, layout.width, layout.height);
      boundsList.add(capsule);
      float anchorX = marker.x;
      float anchorY = marker.y;
      float edgeX = clamp(anchorX, capsule.x() + 3f, capsule.right() - 3f);
      float edgeY = anchorY < capsule.y() ? capsule.y() : capsule.bottom();
      context.drawLine(anchorX, anchorY, edgeX, edgeY, marker.argb, 1f, 0.82f);
      float anchorSize = 5.4f;
      context.fillRounded(
          UiRect.of(
              anchorX - anchorSize * 0.5f, anchorY - anchorSize * 0.5f, anchorSize, anchorSize),
          anchorSize * 0.5f,
          background,
          0.94f);
      float dotSize = 3.2f;
      context.fillRounded(
          UiRect.of(anchorX - dotSize * 0.5f, anchorY - dotSize * 0.5f, dotSize, dotSize),
          dotSize * 0.5f,
          marker.argb,
          0.98f);
      context.fillRounded(capsule, capsule.height() * 0.5f, marker.argb, 0.94f);
      UiRect inner =
          UiRect.of(
              capsule.x() + 4f, capsule.y(), Math.max(1f, capsule.width() - 8f), capsule.height());
      context.drawText(
          fitLine(context, marker.code, UI_FONT, Math.max(1f, inner.width())),
          inner,
          UI_FONT,
          0xffffffff,
          1f,
          UiTextAlignment.CENTER);
    }
    markerBounds = Collections.unmodifiableList(boundsList);
  }

  private void paintIndicatorsAndVolume(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      GeometryV1 current,
      PriceChartContentV1.FrameV1 currentFrame) {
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
        if (hoveredIndex >= 0 && hoveredIndex < current.volumeBars.size()) {
          UiRect bar = current.volumeBars.get(hoveredIndex);
          if (bar.isPositive()) {
            UiRect highlight =
                UiRect.of(bar.x() - 2f, bar.y() - 1f, bar.width() + 4f, bar.height() + 1f);
            context.fillRounded(highlight, 2f, palette.text(), 0.14f);
            context.strokeRounded(highlight, 2f, palette.text(), 1f, 0.58f);
          }
        }
      } finally {
        context.popClip();
      }
      paintPaneLegend(
          context,
          pane,
          content.copy().volumeLegendParts(currentFrame),
          content.copy().volumeLegend(currentFrame),
          palette.muted());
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
      paintPaneLegend(
          context,
          pane,
          content.copy().indicatorLegendParts(currentFrame),
          content.copy().indicatorLegend(currentFrame),
          palette.info());
    }
  }

  private static void paintPaneLegend(
      UiRenderContext context,
      UiRect pane,
      List<PriceChartContentV1.LabelPartV1> parts,
      String fallbackText,
      int fallbackColor) {
    if (!pane.isPositive()) {
      return;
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
      return;
    }
    float maximumInnerWidth = Math.max(1f, pane.width() - 12f);
    float veilWidth =
        Math.min(
            Math.max(1f, pane.width() - 8f),
            Math.max(28f, partsWidth(context, resolved, BODY_FONT) + 12f));
    UiRect veil = UiRect.of(pane.x() + 4f, pane.y() + 2f, veilWidth, 16f);
    UiTheme.Colors colors = context.theme().colors();
    context.fillRounded(veil, 5f, colors.surface(), 0.92f);
    context.strokeRounded(veil, 5f, colors.border(), 1f, 0.42f);
    UiRect textRect = UiRect.of(veil.x() + 6f, veil.y(), Math.max(1f, veil.width() - 12f), 16f);
    if (!paintParts(context, resolved, textRect, BODY_FONT, fallbackColor)) {
      String fitted = fitLine(context, fallbackText, BODY_FONT, maximumInnerWidth);
      if (fitted != null && !fitted.isEmpty()) {
        context.drawText(
            fitted,
            UiRect.of(textRect.x(), textRect.y(), maximumInnerWidth, textRect.height()),
            BODY_FONT,
            fallbackColor,
            1f,
            UiTextAlignment.LEFT);
      }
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
      PriceChartContentV1.FrameV1 currentFrame) {
    if (!currentFrame.cursorActive() || hoveredIndex < 0) {
      return;
    }
    UiRect primary = plotLayout.primary;
    float bottom = primary.bottom();
    if (plotLayout.volume.isPositive()) {
      bottom = Math.max(bottom, plotLayout.volume.bottom());
    }
    if (plotLayout.indicator.isPositive()) {
      bottom = Math.max(bottom, plotLayout.indicator.bottom());
    }
    bottom = Math.max(bottom, plotLayout.dateAxisY + 15f);
    bottom = Math.min(bounds().bottom(), bottom);
    final float dash = 4.5f;
    final float gap = 3.5f;
    List<UiRenderContext.LineSegment> vertical = new ArrayList<UiRenderContext.LineSegment>();
    for (float y = primary.y(); y < bottom; y += dash + gap) {
      vertical.add(
          new UiRenderContext.LineSegment(cursorX, y, cursorX, Math.min(bottom, y + dash)));
    }
    context.drawLines(vertical, palette.muted(), 1f, 0.72f);
    UiRect paned =
        hoverPane == 3 && plotLayout.tradeShelf.isPositive()
            ? plotLayout.tradeShelf
            : hoverPane == 2 && plotLayout.indicator.isPositive()
                ? plotLayout.indicator
                : hoverPane == 1 && plotLayout.volume.isPositive() ? plotLayout.volume : primary;
    float lineY = clamp(cursorY, paned.y(), paned.bottom());
    List<UiRenderContext.LineSegment> horizontal = new ArrayList<UiRenderContext.LineSegment>();
    for (float x = paned.x(); x < paned.right(); x += dash + gap) {
      horizontal.add(
          new UiRenderContext.LineSegment(x, lineY, Math.min(paned.right(), x + dash), lineY));
    }
    context.drawLines(horizontal, palette.muted(), 1f, 0.64f);
  }

  private void paintPriceAxis(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      GeometryV1 current,
      PriceChartContentV1.FrameV1 currentFrame) {
    latestPriceTagBounds = UiRect.EMPTY;
    cursorPriceTagBounds = UiRect.EMPTY;
    previousCloseTagBounds = UiRect.EMPTY;
    paintedAxisTickCount = 0;
    if (!current.layout.primary.isPositive()) {
      priceAxisLabelBounds = Collections.emptyList();
      return;
    }
    UiRect axis = current.layout.axis;
    UiRect primary = current.layout.primary;
    long minimum = current.geometryPriceRange.minimum();
    long maximum = current.geometryPriceRange.maximum();
    long span = Math.max(1L, current.geometryPriceRange.span());
    long referenceRaw = content.candles().get(content.candles().size() - 1).open();
    float tagWidth = Math.max(1f, axis.width() - 6f);
    float tagHeight = 16f;
    float tagMinY = primary.y() + 1f;
    float tagMaxY = Math.max(tagMinY, primary.bottom() - tagHeight - 1f);
    List<UiRect> tagObstacles = new ArrayList<UiRect>(3);
    UiRect latestTag = UiRect.EMPTY;
    if (current.latestVisible) {
      latestTag =
          placeAlongY(
              axis.x() + 3f,
              current.latestY - tagHeight * 0.5f,
              tagWidth,
              tagHeight,
              tagMinY,
              tagMaxY,
              tagObstacles,
              2f);
      if (latestTag.isPositive()) {
        latestPriceTagBounds = latestTag;
        tagObstacles.add(latestTag);
      }
    }
    UiRect cursorTag = UiRect.EMPTY;
    if (currentFrame.cursorActive() && hoverPane == 0 && cursorPriceRaw > 0L) {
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
        cursorPriceTagBounds = cursorTag;
        tagObstacles.add(cursorTag);
      }
    }
    float previousCloseY = Float.NaN;
    if (referenceRaw >= minimum && referenceRaw <= maximum) {
      previousCloseY = valueToY(referenceRaw, primary, minimum, span);
      previousCloseTagBounds =
          placeAlongY(
              axis.x() + 3f,
              previousCloseY - tagHeight * 0.5f,
              tagWidth,
              tagHeight,
              tagMinY,
              tagMaxY,
              tagObstacles,
              2f);
      if (previousCloseTagBounds.isPositive()) {
        tagObstacles.add(previousCloseTagBounds);
      }
    }
    PriceChartContentV1.CopyV1 copy = content.copy();
    List<PriceChartAxisScaleV1.TickV1> scaleTicks =
        PriceChartAxisScaleV1.ticks(minimum, maximum, TICK_COUNT);
    List<TickLayout> ticks = new ArrayList<TickLayout>(Math.max(2, scaleTicks.size()));
    if (scaleTicks.isEmpty()) {
      addTickLayout(ticks, minimum, primary, minimum, span, referenceRaw, palette, copy);
      if (maximum > minimum) {
        addTickLayout(ticks, maximum, primary, minimum, span, referenceRaw, palette, copy);
      }
    } else {
      for (PriceChartAxisScaleV1.TickV1 tick : scaleTicks) {
        addTickLayout(ticks, tick.priceRaw(), primary, minimum, span, referenceRaw, palette, copy);
      }
    }
    ticks.sort((left, right) -> Float.compare(left.targetY, right.targetY));
    List<UiRect> tickObstacles = new ArrayList<UiRect>(tagObstacles);
    float tickMinY = primary.y();
    float tickMaxY = Math.max(tickMinY, primary.bottom() - AXIS_LABEL_HEIGHT);
    for (TickLayout tick : ticks) {
      UiRect placed =
          placeAlongY(
              axis.x() + 4f,
              tick.targetY - AXIS_LABEL_HEIGHT * 0.5f,
              Math.max(1f, axis.width() - 8f),
              AXIS_LABEL_HEIGHT,
              tickMinY,
              tickMaxY,
              tickObstacles,
              1f);
      tick.y = placed.y();
      tickObstacles.add(placed);
    }
    List<UiRect> result = new ArrayList<UiRect>(ticks.size());
    for (TickLayout tick : ticks) {
      UiRect rect =
          UiRect.of(axis.x() + 4f, tick.y, Math.max(1f, axis.width() - 8f), AXIS_LABEL_HEIGHT);
      result.add(rect);
      boolean hasPercent = tick.percent != null && !tick.percent.isEmpty();
      float priceWidth = hasPercent ? Math.max(28f, rect.width() * 0.52f) : rect.width();
      String priceText = fitLine(context, tick.text, BODY_FONT, priceWidth);
      context.drawText(
          priceText,
          UiRect.of(rect.x(), rect.y(), priceWidth, rect.height()),
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.RIGHT);
      if (hasPercent) {
        float percentX = rect.x() + priceWidth + 2f;
        float percentWidth = Math.max(1f, rect.right() - percentX);
        context.drawText(
            fitLine(context, tick.percent, BODY_FONT, percentWidth),
            UiRect.of(percentX, rect.y(), percentWidth, rect.height()),
            BODY_FONT,
            tick.color,
            1f,
            UiTextAlignment.RIGHT);
      }
    }
    priceAxisLabelBounds = Collections.unmodifiableList(result);
    paintedAxisTickCount = ticks.size();
    if (latestTag.isPositive()) {
      float lineY = clamp(current.latestY, primary.y(), primary.bottom());
      context.drawLine(primary.x(), lineY, latestTag.x(), lineY, current.latestColor, 1.2f, 0.92f);
      drawTagConnector(context, latestTag, lineY, current.latestColor);
      context.fillRounded(latestTag, 4f, current.latestColor, 0.96f);
      String latestText =
          fitLine(
              context,
              content.copy().priceLabel(current.latestRaw),
              BODY_FONT,
              Math.max(1f, latestTag.width() - 10f));
      context.drawText(
          latestText,
          UiRect.of(
              latestTag.x() + 5f,
              latestTag.y(),
              Math.max(1f, latestTag.width() - 10f),
              latestTag.height()),
          BODY_FONT,
          0xffffffff,
          1f,
          UiTextAlignment.RIGHT);
    }
    if (previousCloseTagBounds.isPositive()) {
      if (Float.isFinite(previousCloseY)) {
        context.drawLines(
            dashedHorizontal(primary.x(), primary.right(), previousCloseY, 7f, 4f),
            palette.muted(),
            1f,
            0.58f);
        drawTagConnector(context, previousCloseTagBounds, previousCloseY, palette.muted());
      }
      UiTheme.Colors colors = context.theme().colors();
      context.fillRounded(previousCloseTagBounds, 4f, colors.surface(), 0.96f);
      context.strokeRounded(previousCloseTagBounds, 4f, palette.muted(), 1f, 0.72f);
      String label = copy.previousCloseLabel();
      String previousText =
          label.isEmpty()
              ? copy.priceLabel(referenceRaw)
              : label + " " + copy.priceLabel(referenceRaw);
      context.drawText(
          fitLine(
              context, previousText, BODY_FONT, Math.max(1f, previousCloseTagBounds.width() - 10f)),
          UiRect.of(
              previousCloseTagBounds.x() + 5f,
              previousCloseTagBounds.y(),
              Math.max(1f, previousCloseTagBounds.width() - 10f),
              previousCloseTagBounds.height()),
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.RIGHT);
    }
    if (cursorTag.isPositive()) {
      float lineY = clamp(cursorY, primary.y(), primary.bottom());
      context.drawLine(primary.x(), lineY, cursorTag.x(), lineY, palette.text(), 1f, 0.76f);
      drawTagConnector(context, cursorTag, lineY, palette.text());
      context.fillRounded(cursorTag, 4f, palette.text(), 0.95f);
      String cursorText =
          fitLine(
              context,
              content.copy().priceLabel(cursorPriceRaw),
              BODY_FONT,
              Math.max(1f, cursorTag.width() - 10f));
      context.drawText(
          cursorText,
          UiRect.of(
              cursorTag.x() + 5f,
              cursorTag.y(),
              Math.max(1f, cursorTag.width() - 10f),
              cursorTag.height()),
          BODY_FONT,
          0xffffffff,
          1f,
          UiTextAlignment.RIGHT);
    }
  }

  private static void addTickLayout(
      List<TickLayout> ticks,
      long raw,
      UiRect primary,
      long minimum,
      long span,
      long referenceRaw,
      PriceChartContentV1.PaletteV1 palette,
      PriceChartContentV1.CopyV1 copy) {
    int color =
        raw > referenceRaw ? palette.up() : raw < referenceRaw ? palette.down() : palette.muted();
    ticks.add(
        new TickLayout(
            copy.priceLabel(raw),
            copy.axisPercentLabel(referenceRaw, raw),
            color,
            valueToY(raw, primary, minimum, span)));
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
      PriceChartContentV1.FrameV1 currentFrame) {
    tradePnlTags = Collections.emptyList();
    tradePnlTagBounds = Collections.emptyList();
    UiRect shelf = plotLayout.tradeShelf;
    if (!shelf.isPositive() || content.tradeSummaries().isEmpty()) {
      return;
    }
    PriceChartContentV1.CopyV1 copy = content.copy();
    List<PriceChartProjectedSeriesV1.CandleV1> visible = currentFrame.visibleCandles();
    List<TradePnlTagV1> candidates = new ArrayList<TradePnlTagV1>();
    for (PriceChartTradeSummaryV1.SummaryV1 summary : content.tradeSummaries()) {
      int closeIndex = candleIndexForTimestamp(visible, summary.closeDayId(), summary.closeTick());
      if (closeIndex < 0) {
        continue;
      }
      String text = copy.tradePnlLabel(summary.realizedPnlMinorUnits());
      float width =
          clamp(context.textWidth(text, UI_FONT) + 14f, TRADE_PNL_MIN_WIDTH, TRADE_PNL_MAX_WIDTH);
      float anchorX =
          PriceChartBarGeometryV1.centerX(
              plotLayout.primary.x(), plotLayout.primary.width(), visible.size(), closeIndex);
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
    if (candidates.isEmpty()) {
      return;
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
    List<TradePnlTagV1> display = fitTradePnlTags(candidates, context, copy, shelf);
    if (display.isEmpty()) {
      return;
    }
    layoutTradePnlTags(display, shelf);
    List<UiRect> bounds = new ArrayList<UiRect>(display.size());
    UiRect axis = plotLayout.axis;
    UiRect lane =
        UiRect.of(
            plotLayout.primary.x(),
            shelf.y(),
            Math.max(1f, plotLayout.primary.width() + axis.width()),
            shelf.height());
    context.pushClip(lane);
    try {
      context.fill(lane, palette.info(), 0.075f);
      context.fill(UiRect.of(lane.x(), lane.y(), lane.width(), 1f), palette.info(), 0.20f);
      context.fill(
          UiRect.of(lane.x(), lane.bottom() - 1f, lane.width(), 1f), palette.grid(), 0.72f);
      context.fill(UiRect.of(axis.x(), lane.y(), 1f, lane.height()), palette.grid(), 0.80f);
      String laneLabel = copy.tradeLaneLabel();
      String laneCount = copy.tradeLaneCountLabel(candidates.size());
      float countWidth = context.textWidth(laneCount, BODY_FONT);
      float labelX = axis.x() + 12f;
      float labelMaximum = Math.max(1f, axis.width() - (labelX - axis.x()) - countWidth - 12f);
      String fittedLaneLabel = fitLine(context, laneLabel, BODY_FONT, labelMaximum);
      if (fittedLaneLabel != null && !fittedLaneLabel.isEmpty()) {
        context.fillRounded(
            UiRect.of(axis.x() + 6f, shelf.y() + shelf.height() * 0.5f - 2f, 4f, 4f),
            2f,
            palette.info(),
            0.94f);
        context.drawText(
            fittedLaneLabel,
            UiRect.of(
                labelX,
                shelf.y(),
                Math.max(1f, context.textWidth(fittedLaneLabel, BODY_FONT)),
                shelf.height()),
            BODY_FONT,
            palette.info(),
            1f,
            UiTextAlignment.LEFT);
      }
      context.drawText(
          fitLine(context, laneCount, BODY_FONT, Math.max(1f, axis.width() - 8f)),
          UiRect.of(axis.x() + 4f, shelf.y(), Math.max(1f, axis.width() - 10f), shelf.height()),
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.RIGHT);
      for (TradePnlTagV1 tag : display) {
        UiRect rect = UiRect.of(tag.x, tag.y, tag.width, tag.height);
        bounds.add(rect);
        if (tag.summary != null && tag.candleIndex >= 0) {
          float anchorX =
              PriceChartBarGeometryV1.centerX(
                  plotLayout.primary.x(),
                  plotLayout.primary.width(),
                  visible.size(),
                  tag.candleIndex);
          context.drawLine(
              anchorX,
              shelf.y(),
              rect.x() + rect.width() * 0.5f,
              rect.y() + 1f,
              palette.warm(),
              1f,
              0.48f);
        }
        boolean active =
            tag.summary != null
                && hoveredTradeFillId != null
                && hoveredTradeFillId.equals(tag.summary.closeFillId());
        int fillColor = active ? 0xffffe7b0 : 0xfffff4d8;
        context.fillRounded(rect, 4f, fillColor, 0.98f);
        context.strokeRounded(rect, 4f, palette.warm(), active ? 1.3f : 1f, active ? 0.96f : 0.72f);
        context.fillRounded(
            UiRect.of(rect.x() + 2f, rect.y() + 2f, 2f, Math.max(1f, rect.height() - 4f)),
            1f,
            palette.warm(),
            0.90f);
        int textColor;
        if (tag.summary == null) {
          textColor = palette.muted();
        } else {
          textColor =
              tag.realizedPnl > 0L
                  ? palette.up()
                  : tag.realizedPnl < 0L ? palette.down() : palette.text();
        }
        drawTextPart(
            context,
            fitLine(context, tag.text, UI_FONT, Math.max(1f, rect.width() - 12f)),
            UiRect.of(rect.x() + 7f, rect.y(), Math.max(1f, rect.width() - 12f), rect.height()),
            UI_FONT,
            textColor,
            tag.summary != null);
      }
    } finally {
      context.popClip();
    }
    tradePnlTags = Collections.unmodifiableList(display);
    tradePnlTagBounds = Collections.unmodifiableList(bounds);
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
              context.textWidth(moreText, UI_FONT) + 14f, TRADE_PNL_MIN_WIDTH, TRADE_PNL_MAX_WIDTH);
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
      GeometryV1 current,
      PriceChartContentV1.FrameV1 currentFrame) {
    tradeCardBounds = UiRect.EMPTY;
    if (!currentFrame.cursorActive()
        || hoverPane != 0 && hoverPane != 3
        || hoveredIndex < 0
        || content.tradeSummaries().isEmpty()) {
      return;
    }
    UiRect primary = current.layout.primary;
    if (primary.width() < 220f || primary.height() < TRADE_CARD_HEIGHT + 12f) {
      return;
    }
    PriceChartTradeSummaryV1.SummaryV1 summary =
        tradeSummaryForHover(currentFrame.visibleCandles());
    if (summary == null) {
      return;
    }
    long minimum = current.geometryPriceRange.minimum();
    long span = Math.max(1L, current.geometryPriceRange.span());
    float cardWidth = Math.min(TRADE_CARD_WIDTH, Math.max(180f, primary.width() - 12f));
    float cardHeight = TRADE_CARD_HEIGHT;
    float closeX =
        PriceChartBarGeometryV1.centerX(
            primary.x(), primary.width(), currentFrame.visibleCandles().size(), hoveredIndex);
    float closeY =
        clamp(
            valueToY(summary.closePriceRaw(), primary, minimum, span),
            primary.y(),
            primary.bottom());
    List<UiRect> candleObstacles = tradeCandleObstacles(current);
    List<UiRect> labelObstacles = new ArrayList<UiRect>();
    labelObstacles.addAll(markerBounds);
    labelObstacles.addAll(overlayLabelBounds);
    UiRect card =
        chooseTradeCardBounds(
            primary, cardWidth, cardHeight, closeX, closeY, candleObstacles, labelObstacles);
    if (!card.isPositive()) {
      return;
    }
    tradeCardBounds = card;
    float[] edge = nearestCardEdge(card, closeX, closeY);
    List<UiRenderContext.LineSegment> guide =
        dashedSegment(edge[0], edge[1], closeX, closeY, 5f, 3f);
    context.drawLines(guide, palette.warm(), 1.15f, 0.88f);
    float dotOuter = 7f;
    context.fillRounded(
        UiRect.of(closeX - dotOuter * 0.5f, closeY - dotOuter * 0.5f, dotOuter, dotOuter),
        dotOuter * 0.5f,
        context.theme().colors().surface(),
        0.98f);
    context.strokeRounded(
        UiRect.of(closeX - dotOuter * 0.5f, closeY - dotOuter * 0.5f, dotOuter, dotOuter),
        dotOuter * 0.5f,
        palette.warm(),
        1.5f,
        0.96f);
    float dotInner = 3.2f;
    context.fillRounded(
        UiRect.of(closeX - dotInner * 0.5f, closeY - dotInner * 0.5f, dotInner, dotInner),
        dotInner * 0.5f,
        palette.warm(),
        0.98f);

    long realizedPnl = summary.realizedPnlMinorUnits();
    int pnlColor =
        realizedPnl > 0L ? palette.up() : realizedPnl < 0L ? palette.down() : palette.muted();
    UiTheme.Colors colors = context.theme().colors();
    context.fillRounded(card, 10f, colors.surface(), 0.98f);
    context.strokeRounded(card, 10f, palette.warm(), 1.2f, 0.78f);
    PriceChartContentV1.CopyV1 copy = content.copy();
    float left = card.x() + 10f;
    float right = card.right() - 10f;
    float innerWidth = Math.max(1f, right - left);
    drawCardLabeledValue(
        context,
        copy.tradeProfitLabel(),
        copy.tradePnlLabel(realizedPnl),
        card.x() + 10f,
        card.y() + 7f,
        innerWidth,
        18f,
        pnlColor,
        palette,
        UI_FONT,
        true);
    long costMinorUnits = summary.costMinorUnits().orElse(0L);
    String returnText = copy.tradeReturnLabel(realizedPnl, costMinorUnits);
    if (!returnText.isEmpty()) {
      float returnWidth = Math.min(86f, context.textWidth(returnText, BODY_FONT));
      context.drawText(
          fitLine(context, returnText, BODY_FONT, returnWidth),
          UiRect.of(right - returnWidth, card.y() + 7f, returnWidth, 18f),
          BODY_FONT,
          pnlColor,
          1f,
          UiTextAlignment.RIGHT);
    }
    drawCardLabeledValue(
        context,
        copy.tradeHoldingLabel(),
        copy.tradeQuantityLabel(summary.quantityUnits()),
        card.x() + 10f,
        card.y() + 26f,
        innerWidth,
        16f,
        palette.text(),
        palette,
        BODY_FONT,
        false);
    context.fill(UiRect.of(left, card.y() + 44f, innerWidth, 1f), colors.border(), 0.55f);
    String prices =
        copy.priceLabel(summary.openPriceRaw())
            + "  ->  "
            + copy.priceLabel(summary.closePriceRaw());
    context.drawText(
        fitLine(context, prices, UI_FONT, innerWidth),
        UiRect.of(left, card.y() + 48f, innerWidth, 16f),
        UI_FONT,
        palette.text(),
        1f,
        UiTextAlignment.LEFT);
    String dates =
        copy.dateLabel(summary.openDayId(), summary.openTick())
            + "  -  "
            + copy.dateLabel(summary.closeDayId(), summary.closeTick());
    context.drawText(
        fitLine(context, dates, BODY_FONT, innerWidth),
        UiRect.of(left, card.y() + 66f, innerWidth, 14f),
        BODY_FONT,
        palette.muted(),
        1f,
        UiTextAlignment.LEFT);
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

  private static void drawCardLabeledValue(
      UiRenderContext context,
      String label,
      String value,
      float x,
      float y,
      float width,
      float height,
      int valueColor,
      PriceChartContentV1.PaletteV1 palette,
      String valueFont,
      boolean bold) {
    String safeLabel = label == null ? "" : label;
    String safeValue = value == null ? "" : value;
    float labelWidth = Math.min(46f, Math.max(18f, context.textWidth(safeLabel, BODY_FONT) + 4f));
    context.drawText(
        fitLine(context, safeLabel, BODY_FONT, labelWidth),
        UiRect.of(x, y, labelWidth, height),
        BODY_FONT,
        palette.muted(),
        1f,
        UiTextAlignment.LEFT);
    float valueX = x + labelWidth + 4f;
    float valueWidth = Math.max(1f, x + width - valueX);
    UiRect valueBounds = UiRect.of(valueX, y, valueWidth, height);
    String fitted = fitLine(context, safeValue, valueFont, valueWidth);
    if (bold) {
      drawTextPart(context, fitted, valueBounds, valueFont, valueColor, true);
    } else {
      context.drawText(fitted, valueBounds, valueFont, valueColor, 1f, UiTextAlignment.LEFT);
    }
  }

  private void paintAxisAndLegend(
      UiRenderContext context,
      PriceChartContentV1.PaletteV1 palette,
      PriceChartContentV1.FrameV1 currentFrame,
      GeometryV1 current) {
    // 日期刻度取少量等距锚点；最新日期常驻右端深色标签，光标日期单独避让。
    List<PriceChartProjectedSeriesV1.CandleV1> visible = currentFrame.visibleCandles();
    if (visible.isEmpty()) {
      return;
    }
    UiRect primary = plotLayout.primary;
    PriceChartProjectedSeriesV1.CandleV1 last = visible.get(visible.size() - 1);
    String latestDate = content.copy().dateLabel(last.endDayId(), last.endTick());
    String latestFitted =
        fitLine(context, latestDate, BODY_FONT, Math.max(48f, primary.width() * 0.24f));
    float latestWidth =
        Math.min(
            primary.width() * 0.3f,
            Math.max(48f, context.textWidth(latestFitted, BODY_FONT) + 12f));
    UiRect latestTag =
        UiRect.of(
            Math.max(primary.x(), primary.right() - latestWidth),
            plotLayout.dateAxisY,
            latestWidth,
            16f);
    UiRect cursorTag = UiRect.EMPTY;
    String cursorFitted = "";
    if (hoveredIndex >= 0 && hoveredIndex < visible.size()) {
      PriceChartProjectedSeriesV1.CandleV1 candle = visible.get(hoveredIndex);
      String cursorDate = content.copy().dateLabel(candle.endDayId(), candle.endTick());
      cursorFitted =
          fitLine(context, cursorDate, BODY_FONT, Math.max(40f, primary.width() * 0.24f));
      float width =
          Math.min(
              primary.width() * 0.3f,
              Math.max(48f, context.textWidth(cursorFitted, BODY_FONT) + 12f));
      float x = clamp(cursorX - width * 0.5f, primary.x(), primary.right() - width);
      if (overlapsWithGap(UiRect.of(x, plotLayout.dateAxisY, width, 16f), latestTag, 2f)) {
        x = latestTag.x() - width - 4f;
      }
      cursorTag =
          UiRect.of(
              Math.max(primary.x(), Math.min(x, primary.right() - width)),
              plotLayout.dateAxisY,
              width,
              16f);
    }
    int count = Math.min(5, visible.size());
    float labelWidth = Math.min(92f, Math.max(48f, primary.width() / 5f));
    for (int index = 0; index < count; index++) {
      int candleIndex =
          count == 1 ? 0 : (int) Math.round(index * (visible.size() - 1d) / (count - 1d));
      PriceChartProjectedSeriesV1.CandleV1 candle = visible.get(candleIndex);
      String text =
          fitLine(
              context,
              content.copy().dateLabel(candle.endDayId(), candle.endTick()),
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
      UiRect labelRect = UiRect.of(labelX, plotLayout.dateAxisY, labelWidth, 14f);
      if (overlapsWithGap(labelRect, latestTag, 2f)
          || (cursorTag.isPositive() && overlapsWithGap(labelRect, cursorTag, 2f))) {
        continue;
      }
      context.drawText(text, labelRect, BODY_FONT, palette.muted(), 1f, UiTextAlignment.CENTER);
    }
    String help = fitLine(context, content.helpText(), BODY_FONT, Math.max(1f, bounds().width()));
    if (!help.isEmpty()) {
      context.drawText(
          help,
          UiRect.of(bounds().x(), plotLayout.helpY, bounds().width(), 14f),
          BODY_FONT,
          palette.muted(),
          1f,
          UiTextAlignment.LEFT);
    }
    // 常驻最新日期深色标签。
    context.fillRounded(latestTag, 4f, palette.text(), 0.95f);
    context.drawText(
        latestFitted,
        UiRect.of(
            latestTag.x() + 5f,
            latestTag.y(),
            Math.max(1f, latestTag.width() - 10f),
            latestTag.height()),
        BODY_FONT,
        0xffffffff,
        1f,
        UiTextAlignment.CENTER);
    if (cursorTag.isPositive()) {
      context.fillRounded(cursorTag, 4f, palette.text(), 0.95f);
      context.drawText(
          cursorFitted,
          UiRect.of(
              cursorTag.x() + 5f,
              cursorTag.y(),
              Math.max(1f, cursorTag.width() - 10f),
              cursorTag.height()),
          BODY_FONT,
          0xffffffff,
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
    frame =
        buildFrame(
            currentGeometry.geometrySeries,
            currentGeometry.geometryPriceRange,
            currentGeometry.geometryVisible,
            currentGeometry.geometryActivityTotal,
            currentGeometry.geometryActivityAvailable,
            plotLayout);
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
    if (current != null && plotLayout.primary.isPositive()) {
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
      UiRect hit = UiRect.of(tag.x - 2f, tag.y, tag.width + 4f, tag.height);
      if (hit.contains(x, y)) {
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
        String code =
            overlay.kind() == PriceChartOverlayProjectionV1.Kind.RISK_FILL
                ? "T"
                : overlay.kind() == PriceChartOverlayProjectionV1.Kind.BUY_FILL ? "B" : "S";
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
    float shelfHeight =
        !content.tradeSummaries().isEmpty() && budget.primaryPlotHeight() >= 110f
            ? TRADE_PNL_SHELF_HEIGHT
            : 0f;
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

  private static String fitLine(
      UiRenderContext context, String text, String fontKey, float maximumWidth) {
    String safe = text == null ? "" : text;
    if (maximumWidth <= 0f || safe.isEmpty()) {
      return safe;
    }
    if (context.textWidth(safe, fontKey) <= maximumWidth) {
      return safe;
    }
    String ellipsis = "...";
    float ellipsisWidth = context.textWidth(ellipsis, fontKey);
    if (ellipsisWidth >= maximumWidth) {
      return "";
    }
    int end = safe.length();
    while (end > 0) {
      end = safe.offsetByCodePoints(end, -1);
      String candidate = safe.substring(0, end) + ellipsis;
      if (context.textWidth(candidate, fontKey) <= maximumWidth) {
        return candidate;
      }
    }
    return ellipsis;
  }

  private static float clamp(float value, float minimum, float maximum) {
    return Math.max(minimum, Math.min(maximum, value));
  }

  private void invalidateGeometryWithoutPaint() {
    geometry = null;
    frame = null;
  }

  private void invalidateGeometry() {
    geometry = null;
    frame = null;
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

  private static final class OverlayLabelLayout {
    private final String text;
    private final float width;
    private final float targetY;
    private final float lineY;
    private final int argb;
    private float y;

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

    private MarkerLayout(TradeMarkerV1 marker, float x, float y, float width, float height) {
      this.marker = marker;
      this.x = x;
      this.y = y;
      this.width = width;
      this.height = height;
    }
  }

  private static final class TickLayout {
    private final String text;
    private final String percent;
    private final int color;
    private final float targetY;
    private float y;

    private TickLayout(String text, String percent, int color, float targetY) {
      this.text = text;
      this.percent = percent;
      this.color = color;
      this.targetY = targetY;
      this.y = targetY;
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
