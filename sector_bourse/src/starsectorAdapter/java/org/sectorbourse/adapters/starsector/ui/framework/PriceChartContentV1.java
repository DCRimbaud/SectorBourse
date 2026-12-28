/*
 * 职责：声明 retained K 线页面的工具动作、蜡烛/指标/覆盖层数据、初始双轴视口和动态玩家文案回调。
 * 输入/输出：业务层输出已过滤的不可变序列、稳定动作身份与回调；视图输出共享 retained 节点。
 * 不变量：动作身份唯一；蜡烛数量和初始视口总量一致；空内容必须带可读状态；回调不得修改业务 owner。
 * 边界：不读取运行时、不格式化业务状态、不执行交易，也不直接依赖 GL 或 Java2D。
 * 失败语义：空副本、重复动作、非法视口或空回调在构造期拒绝；未知指标由调用方在构建前归一。
 * 最近修改：2026-12-15。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import edu.umd.cs.findbugs.annotations.SuppressFBWarnings;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.OptionalLong;
import java.util.Set;
import org.sectorbourse.ui.PriceChartEventMarkerProjectionV1;
import org.sectorbourse.ui.PriceChartIndicatorV1;
import org.sectorbourse.ui.PriceChartOverlayProjectionV1;
import org.sectorbourse.ui.PriceChartPriceViewportV1;
import org.sectorbourse.ui.PriceChartProjectedSeriesV1;
import org.sectorbourse.ui.PriceChartRenderSeriesV1;
import org.sectorbourse.ui.PriceChartViewportV1;
import org.sectorbourse.ui.TradingWorkstationPaletteV1;

/** 运行时与 Java2D 预览共同消费的 K 线内容规格。 */
public final class PriceChartContentV1 {
  /** 主图显示模式。 */
  public enum ModeV1 {
    CANDLE,
    LINE
  }

  /** 工具动作的文字和选中语义色。 */
  public enum ToneV1 {
    TEXT,
    MUTED,
    INFO,
    ACCENT,
    POSITIVE,
    NEGATIVE,
    WARNING,
    FOCUS,
    MA5,
    MA10,
    MA20,
    WARM;

    public int argb() {
      UiTheme.Colors colors = UiTheme.defaults().colors();
      switch (this) {
        case MUTED:
          return colors.mutedText();
        case INFO:
          return colors.info();
        case ACCENT:
          return colors.focus();
        case POSITIVE:
          return colors.positive();
        case NEGATIVE:
          return colors.negative();
        case WARNING:
          return colors.warning();
        case FOCUS:
          return colors.focus();
        case MA5:
          return PaletteV1.defaults().ma5();
        case MA10:
          return PaletteV1.defaults().ma10();
        case MA20:
          return PaletteV1.defaults().ma20();
        case WARM:
          return 0xffb45309;
        case TEXT:
        default:
          return colors.text();
      }
    }
  }

  /** 带语义色的一段抬头/图例文本；canvas 只按顺序绘制，不拼装业务单位。 */
  public static final class LabelPartV1 {
    private final String text;
    private final ToneV1 tone;
    private final String fontKey;
    private final boolean emphasized;

    public LabelPartV1(String text, ToneV1 tone) {
      this(text, tone, "default", false);
    }

    public LabelPartV1(String text, ToneV1 tone, String fontKey, boolean emphasized) {
      this.text = text == null ? "" : text;
      this.tone = Objects.requireNonNull(tone, "tone");
      this.fontKey = requireText(fontKey, "label fontKey");
      this.emphasized = emphasized;
    }

    public String text() {
      return text;
    }

    public ToneV1 tone() {
      return tone;
    }

    public String fontKey() {
      return fontKey;
    }

    public boolean emphasized() {
      return emphasized;
    }
  }

  /** 工具动作位于左侧周期组还是右侧图表控制组。 */
  public enum AlignmentV1 {
    LEFT,
    RIGHT
  }

  /** 一个可禁用、可选中且带稳定身份的工具动作。 */
  public static final class ActionV1 {
    private final String id;
    private final String label;
    private final boolean enabled;
    private final boolean selected;
    private final ToneV1 tone;
    private final AlignmentV1 alignment;
    private final Runnable activation;

    public ActionV1(
        String id,
        String label,
        boolean enabled,
        boolean selected,
        ToneV1 tone,
        AlignmentV1 alignment,
        Runnable activation) {
      this.id = requireText(id, "action id");
      this.label = requireText(label, "action label");
      this.enabled = enabled;
      this.selected = selected;
      this.tone = Objects.requireNonNull(tone, "tone");
      this.alignment = Objects.requireNonNull(alignment, "alignment");
      this.activation = Objects.requireNonNull(activation, "activation");
    }

    public String id() {
      return id;
    }

    public String label() {
      return label;
    }

    public boolean enabled() {
      return enabled;
    }

    public boolean selected() {
      return selected;
    }

    public ToneV1 tone() {
      return tone;
    }

    public AlignmentV1 alignment() {
      return alignment;
    }

    public Runnable activation() {
      return activation;
    }
  }

  /** 运行时和预览共享的图表颜色 token。 */
  public static final class PaletteV1 {
    private final int up;
    private final int down;
    private final int accent;
    private final int info;
    private final int grid;
    private final int text;
    private final int muted;
    private final int warm;
    private final int ma5;
    private final int ma10;
    private final int ma20;

    public PaletteV1(
        int up,
        int down,
        int accent,
        int info,
        int grid,
        int text,
        int muted,
        int warm,
        int ma5,
        int ma10,
        int ma20) {
      this.up = up;
      this.down = down;
      this.accent = accent;
      this.info = info;
      this.grid = grid;
      this.text = text;
      this.muted = muted;
      this.warm = warm;
      this.ma5 = ma5;
      this.ma10 = ma10;
      this.ma20 = ma20;
    }

    public static PaletteV1 defaults() {
      UiTheme.Colors colors = UiTheme.defaults().colors();
      return new PaletteV1(
          colors.positive(),
          colors.negative(),
          colors.focus(),
          colors.info(),
          TradingWorkstationPaletteV1.GRID,
          colors.text(),
          colors.mutedText(),
          0xffb45309,
          0xffb45309,
          0xff2563eb,
          0xff7c3aed);
    }

    public int up() {
      return up;
    }

    public int down() {
      return down;
    }

    public int accent() {
      return accent;
    }

    public int info() {
      return info;
    }

    public int grid() {
      return grid;
    }

    public int text() {
      return text;
    }

    public int muted() {
      return muted;
    }

    public int warm() {
      return warm;
    }

    public int ma5() {
      return ma5;
    }

    public int ma10() {
      return ma10;
    }

    public int ma20() {
      return ma20;
    }
  }

  /** 画布在滚轮、拖动和提交边界写回本地显示状态的监听器。 */
  @FunctionalInterface
  public interface ViewportListenerV1 {
    void changed(
        PriceChartViewportV1 horizontal, PriceChartPriceViewportV1 vertical, boolean committed);
  }

  /** 画布动态格式化玩家文案与坐标标签的端口。 */
  public interface CopyV1 {
    /** 标的显示名；为空时图表不绘制标题。 */
    default String instrumentName() {
      return "";
    }

    /** 标的名称的独立 ARGB 颜色；零值表示沿用图表正文色。 */
    default int instrumentNameColorArgb() {
      return 0;
    }

    /** 当前周期玩家可读名称。 */
    default String periodLabel() {
      return "";
    }

    default String openLabel() {
      return "O";
    }

    default String highLabel() {
      return "H";
    }

    default String lowLabel() {
      return "L";
    }

    default String closeLabel() {
      return "C";
    }

    default String volumeLabel() {
      return "VOL";
    }

    default String previousCloseLabel() {
      return "PREV";
    }

    default String tradeProfitLabel() {
      return "PnL";
    }

    default String tradeHoldingLabel() {
      return "QTY";
    }

    String ohlcHeader(FrameV1 frame);

    String readout(FrameV1 frame);

    String indicatorLegend(FrameV1 frame);

    String priceLabel(long raw);

    String dateLabel(long dayId, long tick);

    String overlayLabel(PriceChartOverlayProjectionV1.Kind kind, long priceRaw);

    /** 覆盖层按同价同类型聚合后的玩家文案；默认追加通用数量。 */
    default String overlayLabel(PriceChartOverlayProjectionV1.Kind kind, long priceRaw, int count) {
      String base = overlayLabel(kind, priceRaw);
      return count > 1 && base != null && !base.isEmpty() ? base + " ×" + count : base;
    }

    /** 右轴整档刻度相对参考价的涨跌幅。 */
    default String axisPercentLabel(long referenceRaw, long priceRaw) {
      return "";
    }

    /** 已实现盈亏玩家可读金额。 */
    default String tradePnlLabel(long realizedPnlMinorUnits) {
      return Long.toString(realizedPnlMinorUnits);
    }

    /** 往返交易收益率。 */
    default String tradeReturnLabel(long realizedPnlMinorUnits, long costMinorUnits) {
      return "";
    }

    /** 往返交易数量玩家可读文本。 */
    default String tradeQuantityLabel(long quantityUnits) {
      return Long.toString(quantityUnits);
    }

    /** 底部交易盈亏轨被截断时的汇总标签。 */
    default String tradeMoreLabel(int count) {
      return "+" + count;
    }

    /** 底部回合泳道标题。 */
    default String tradeLaneLabel() {
      return "Round trips";
    }

    /** 底部回合泳道当前可见往返笔数。 */
    default String tradeLaneCountLabel(int count) {
      return Integer.toString(count);
    }

    /** 回合泳道当前窗口没有已平仓往返时的空态提示。 */
    default String tradeLaneEmptyLabel() {
      return "No closed round trips in this window";
    }

    /** 成交量数值的玩家可读文本；不显示内部字段名。 */
    default String volumeValueLabel(long volumeUnits) {
      return volumeUnits > 0L ? Long.toString(volumeUnits) : "-";
    }

    /** 可选：按语义着色的成交量读数。 */
    default List<LabelPartV1> volumeLegendParts(FrameV1 frame) {
      return null;
    }

    /** 可选：按语义着色的 OHLC 抬头；返回 null 时画布回退到 {@link #ohlcHeader(FrameV1)}。 */
    default List<LabelPartV1> ohlcHeaderParts(FrameV1 frame) {
      return null;
    }

    /** 可选：按语义着色的均线读数；返回 null 时画布回退到 {@link #readout(FrameV1)}。 */
    default List<LabelPartV1> readoutParts(FrameV1 frame) {
      return null;
    }

    /** 可选：按语义着色的指标抬头；返回 null 时画布回退到 {@link #indicatorLegend(FrameV1)}。 */
    default List<LabelPartV1> indicatorLegendParts(FrameV1 frame) {
      return null;
    }

    /** 可选：成交量区左上角读数；空串时不绘制。 */
    default String volumeLegend(FrameV1 frame) {
      return "";
    }
  }

  /** 一次绘制帧的只读派生状态，供动态文案和测试检查。 */
  public static final class FrameV1 {
    private final PriceChartViewportV1 viewport;
    private final PriceChartPriceViewportV1.RangeV1 priceRange;
    private final int totalPoints;
    private final int visibleStart;
    private final int visibleCount;
    private final List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles;
    private final PriceChartRenderSeriesV1 renderSeries;
    private final PriceChartProjectedSeriesV1.CandleV1 headerCandle;
    private final long headerOpen;
    private final long headerHigh;
    private final long headerLow;
    private final long headerClose;
    private final int hoveredIndex;
    private final long cursorPriceRaw;
    private final long activityTotal;
    private final boolean activityAvailable;
    private final OptionalLong volumeMovingAverage5Units;
    private final OptionalLong volumeMovingAverage10Units;
    private final PriceChartIndicatorV1 indicator;

    FrameV1(
        PriceChartViewportV1 viewport,
        PriceChartPriceViewportV1.RangeV1 priceRange,
        List<PriceChartProjectedSeriesV1.CandleV1> allCandles,
        PriceChartRenderSeriesV1 renderSeries,
        PriceChartProjectedSeriesV1.CandleV1 headerCandle,
        long headerOpen,
        long headerHigh,
        long headerLow,
        long headerClose,
        int hoveredIndex,
        long cursorPriceRaw,
        long activityTotal,
        boolean activityAvailable,
        OptionalLong volumeMovingAverage5Units,
        OptionalLong volumeMovingAverage10Units,
        PriceChartIndicatorV1 indicator) {
      this.viewport = viewport;
      this.priceRange = priceRange;
      totalPoints = allCandles.size();
      visibleStart = viewport.startIndex();
      visibleCount = viewport.visiblePointCount();
      visibleCandles =
          Collections.unmodifiableList(
              new ArrayList<PriceChartProjectedSeriesV1.CandleV1>(
                  allCandles.subList(visibleStart, viewport.endExclusive())));
      this.renderSeries = renderSeries;
      this.headerCandle = headerCandle;
      this.headerOpen = headerOpen;
      this.headerHigh = headerHigh;
      this.headerLow = headerLow;
      this.headerClose = headerClose;
      this.hoveredIndex = hoveredIndex;
      this.cursorPriceRaw = cursorPriceRaw;
      this.activityTotal = activityTotal;
      this.activityAvailable = activityAvailable;
      this.volumeMovingAverage5Units =
          Objects.requireNonNull(volumeMovingAverage5Units, "volumeMovingAverage5Units");
      this.volumeMovingAverage10Units =
          Objects.requireNonNull(volumeMovingAverage10Units, "volumeMovingAverage10Units");
      this.indicator = indicator;
    }

    public PriceChartViewportV1 viewport() {
      return viewport;
    }

    public PriceChartPriceViewportV1.RangeV1 priceRange() {
      return priceRange;
    }

    public int totalPoints() {
      return totalPoints;
    }

    public int visibleStart() {
      return visibleStart;
    }

    public int visibleCount() {
      return visibleCount;
    }

    public List<PriceChartProjectedSeriesV1.CandleV1> visibleCandles() {
      return visibleCandles;
    }

    public PriceChartRenderSeriesV1 renderSeries() {
      return renderSeries;
    }

    public PriceChartProjectedSeriesV1.CandleV1 headerCandle() {
      return headerCandle;
    }

    public long headerOpen() {
      return headerOpen;
    }

    public long headerHigh() {
      return headerHigh;
    }

    public long headerLow() {
      return headerLow;
    }

    public long headerClose() {
      return headerClose;
    }

    /** 返回相对可见窗口的光标索引；没有光标时为 -1。 */
    public int hoveredIndex() {
      return hoveredIndex;
    }

    public boolean cursorActive() {
      return hoveredIndex >= 0;
    }

    public long cursorPriceRaw() {
      return cursorPriceRaw;
    }

    public long activityTotal() {
      return activityTotal;
    }

    public boolean activityAvailable() {
      return activityAvailable;
    }

    public OptionalLong volumeMovingAverage5Units() {
      return volumeMovingAverage5Units;
    }

    public OptionalLong volumeMovingAverage10Units() {
      return volumeMovingAverage10Units;
    }

    public PriceChartIndicatorV1 indicator() {
      return indicator;
    }
  }

  /** 受控 builder，确保工具动作、窗口和数据总量一致。 */
  public static final class BuilderV1 {
    private final CopyV1 copy;
    private ModeV1 mode = ModeV1.CANDLE;
    private PriceChartIndicatorV1 indicator = PriceChartIndicatorV1.NONE;
    private boolean volumeVisible;
    private List<PriceChartProjectedSeriesV1.CandleV1> candles = Collections.emptyList();
    private List<PriceChartOverlayProjectionV1.OverlayV1> overlays = Collections.emptyList();
    private List<PriceChartTradeSummaryV1.SummaryV1> tradeSummaries = Collections.emptyList();
    private List<PriceChartEventMarkerProjectionV1.InputV1> eventInputs = Collections.emptyList();
    private List<ActionV1> actions = Collections.emptyList();
    private ActionV1 watchlistAction;
    private String emptyMessage = "";
    private String helpText = "";
    private String flatHistoryMessage = "";
    private PriceChartViewportV1 initialViewport = PriceChartViewportV1.initial(0);
    private PriceChartPriceViewportV1 initialPriceViewport = PriceChartPriceViewportV1.initial();
    private String leftToolbarCaption = "";
    private String rightToolbarCaption = "";
    private PaletteV1 palette = PaletteV1.defaults();
    private ViewportListenerV1 listener =
        (horizontal, vertical, committed) -> {
          return;
        };

    public BuilderV1(CopyV1 copy) {
      this.copy = Objects.requireNonNull(copy, "copy");
    }

    public BuilderV1 mode(ModeV1 value) {
      mode = Objects.requireNonNull(value, "mode");
      return this;
    }

    public BuilderV1 indicator(PriceChartIndicatorV1 value) {
      indicator = Objects.requireNonNull(value, "indicator");
      return this;
    }

    public BuilderV1 volumeVisible(boolean value) {
      volumeVisible = value;
      return this;
    }

    public BuilderV1 candles(List<PriceChartProjectedSeriesV1.CandleV1> value) {
      candles =
          value == null
              ? Collections.<PriceChartProjectedSeriesV1.CandleV1>emptyList()
              : Collections.unmodifiableList(
                  new ArrayList<PriceChartProjectedSeriesV1.CandleV1>(value));
      return this;
    }

    public BuilderV1 overlays(List<PriceChartOverlayProjectionV1.OverlayV1> value) {
      overlays =
          value == null
              ? Collections.<PriceChartOverlayProjectionV1.OverlayV1>emptyList()
              : Collections.unmodifiableList(
                  new ArrayList<PriceChartOverlayProjectionV1.OverlayV1>(value));
      return this;
    }

    public BuilderV1 tradeSummaries(List<PriceChartTradeSummaryV1.SummaryV1> value) {
      tradeSummaries =
          value == null
              ? Collections.<PriceChartTradeSummaryV1.SummaryV1>emptyList()
              : Collections.unmodifiableList(
                  new ArrayList<PriceChartTradeSummaryV1.SummaryV1>(value));
      return this;
    }

    public BuilderV1 eventInputs(List<PriceChartEventMarkerProjectionV1.InputV1> value) {
      eventInputs =
          value == null
              ? Collections.<PriceChartEventMarkerProjectionV1.InputV1>emptyList()
              : Collections.unmodifiableList(
                  new ArrayList<PriceChartEventMarkerProjectionV1.InputV1>(value));
      return this;
    }

    public BuilderV1 actions(List<ActionV1> value) {
      actions =
          value == null
              ? Collections.<ActionV1>emptyList()
              : Collections.unmodifiableList(new ArrayList<ActionV1>(value));
      return this;
    }

    public BuilderV1 watchlistAction(ActionV1 value) {
      watchlistAction = value;
      return this;
    }

    public BuilderV1 emptyMessage(String value) {
      emptyMessage = value == null ? "" : value;
      return this;
    }

    public BuilderV1 helpText(String value) {
      helpText = value == null ? "" : value;
      return this;
    }

    public BuilderV1 flatHistoryMessage(String value) {
      flatHistoryMessage = value == null ? "" : value;
      return this;
    }

    public BuilderV1 initialViewport(PriceChartViewportV1 value) {
      initialViewport = Objects.requireNonNull(value, "initialViewport");
      return this;
    }

    public BuilderV1 initialPriceViewport(PriceChartPriceViewportV1 value) {
      initialPriceViewport = Objects.requireNonNull(value, "initialPriceViewport");
      return this;
    }

    public BuilderV1 leftToolbarCaption(String value) {
      leftToolbarCaption = optionalText(value, "left toolbar caption", 64);
      return this;
    }

    public BuilderV1 rightToolbarCaption(String value) {
      rightToolbarCaption = optionalText(value, "right toolbar caption", 64);
      return this;
    }

    public BuilderV1 palette(PaletteV1 value) {
      palette = Objects.requireNonNull(value, "palette");
      return this;
    }

    public BuilderV1 listener(ViewportListenerV1 value) {
      listener = Objects.requireNonNull(value, "listener");
      return this;
    }

    public PriceChartContentV1 build() {
      return new PriceChartContentV1(this);
    }
  }

  private final ModeV1 mode;
  private final PriceChartIndicatorV1 indicator;
  private final boolean volumeVisible;
  private final List<PriceChartProjectedSeriesV1.CandleV1> candles;
  private final List<PriceChartOverlayProjectionV1.OverlayV1> overlays;
  private final List<PriceChartTradeSummaryV1.SummaryV1> tradeSummaries;
  private final List<PriceChartEventMarkerProjectionV1.InputV1> eventInputs;
  private final List<ActionV1> actions;
  private final ActionV1 watchlistAction;
  private final String emptyMessage;
  private final String helpText;
  private final String flatHistoryMessage;
  private final PriceChartViewportV1 initialViewport;
  private final PriceChartPriceViewportV1 initialPriceViewport;
  private final String leftToolbarCaption;
  private final String rightToolbarCaption;
  private final PaletteV1 palette;
  private final ViewportListenerV1 listener;
  private final CopyV1 copy;

  private PriceChartContentV1(BuilderV1 builder) {
    mode = builder.mode;
    indicator = builder.indicator;
    volumeVisible = builder.volumeVisible;
    candles = builder.candles;
    overlays = builder.overlays;
    tradeSummaries = builder.tradeSummaries;
    eventInputs = builder.eventInputs;
    actions = validateActions(builder.actions, builder.watchlistAction);
    watchlistAction = builder.watchlistAction;
    emptyMessage = builder.emptyMessage;
    helpText = builder.helpText;
    flatHistoryMessage = builder.flatHistoryMessage;
    initialViewport = builder.initialViewport.withTotalPoints(candles.size());
    initialPriceViewport = builder.initialPriceViewport;
    leftToolbarCaption = builder.leftToolbarCaption;
    rightToolbarCaption = builder.rightToolbarCaption;
    palette = builder.palette;
    listener = builder.listener;
    copy = builder.copy;
    if (candles.isEmpty() && emptyMessage.trim().isEmpty()) {
      throw new IllegalArgumentException("empty price chart requires a readable message");
    }
  }

  public static BuilderV1 builder(CopyV1 copy) {
    return new BuilderV1(copy);
  }

  public ModeV1 mode() {
    return mode;
  }

  public PriceChartIndicatorV1 indicator() {
    return indicator;
  }

  public boolean volumeVisible() {
    return volumeVisible;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The content spec owns one immutable list snapshot exposed to retained views.")
  public List<PriceChartProjectedSeriesV1.CandleV1> candles() {
    return candles;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The content spec owns one immutable list snapshot exposed to retained views.")
  public List<PriceChartOverlayProjectionV1.OverlayV1> overlays() {
    return overlays;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The content spec owns one immutable trade-summary snapshot exposed to retained views.")
  public List<PriceChartTradeSummaryV1.SummaryV1> tradeSummaries() {
    return tradeSummaries;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The content spec owns one immutable list snapshot exposed to retained views.")
  public List<PriceChartEventMarkerProjectionV1.InputV1> eventInputs() {
    return eventInputs;
  }

  @SuppressFBWarnings(
      value = "EI_EXPOSE_REP",
      justification =
          "The content spec owns one immutable list snapshot exposed to retained views.")
  public List<ActionV1> actions() {
    return actions;
  }

  public ActionV1 watchlistAction() {
    return watchlistAction;
  }

  public String emptyMessage() {
    return emptyMessage;
  }

  public String helpText() {
    return helpText;
  }

  public String flatHistoryMessage() {
    return flatHistoryMessage;
  }

  public PriceChartViewportV1 initialViewport() {
    return initialViewport;
  }

  public PriceChartPriceViewportV1 initialPriceViewport() {
    return initialPriceViewport;
  }

  public String leftToolbarCaption() {
    return leftToolbarCaption;
  }

  public String rightToolbarCaption() {
    return rightToolbarCaption;
  }

  public PaletteV1 palette() {
    return palette;
  }

  public ViewportListenerV1 listener() {
    return listener;
  }

  public CopyV1 copy() {
    return copy;
  }

  private static List<ActionV1> validateActions(List<ActionV1> actions, ActionV1 watchlistAction) {
    List<ActionV1> copied = new ArrayList<ActionV1>(actions.size());
    Set<String> ids = new HashSet<String>();
    for (ActionV1 action : actions) {
      ActionV1 checked = Objects.requireNonNull(action, "action");
      if (!ids.add(checked.id)) {
        throw new IllegalArgumentException("duplicate chart action id: " + checked.id);
      }
      copied.add(checked);
    }
    if (watchlistAction != null && !ids.add(watchlistAction.id)) {
      throw new IllegalArgumentException("duplicate chart action id: " + watchlistAction.id);
    }
    return Collections.unmodifiableList(copied);
  }

  private static String requireText(String value, String field) {
    String checked = Objects.requireNonNull(value, field).trim();
    if (checked.isEmpty() || checked.length() > 120) {
      throw new IllegalArgumentException(field + " must contain 1 to 120 characters");
    }
    return checked;
  }

  private static String optionalText(String value, String field, int maximumLength) {
    String checked = value == null ? "" : value.trim();
    if (checked.length() > maximumLength) {
      throw new IllegalArgumentException(
          field + " must contain at most " + maximumLength + " characters");
    }
    return checked;
  }
}
