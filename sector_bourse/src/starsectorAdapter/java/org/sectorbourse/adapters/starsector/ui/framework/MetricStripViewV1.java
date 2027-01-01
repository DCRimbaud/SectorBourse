/*
 * 职责：把一至多个只读“标签/数值/说明/可选真实走势”指标块排成自适应切角装甲卡片条。
 * 数据流：调用方提供已格式化文本、语义色与可选真实历史序列；视图只负责测量、布局、背景和折线绘制。
 * 不变量：数值与标签左对齐不重叠；走势线只画在卡片预留的右侧安全区；没有真实序列时不生成装饰折线。
 * 边界：不读取快照、不计算业务指标、不承载点击动作；所有行数按内容自然增长。
 * 失败语义：空指标、空标签/数值、非法走势数组或非正参考宽度在构造期拒绝。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 账户、观景台、公司概览和后续只读页面共用的紧凑指标卡条。 */
public final class MetricStripViewV1 extends UiContainer {
  private static final String LABEL_FONT = "default12";
  private static final String VALUE_FONT = "default24bold";
  private static final String CAPTION_FONT = "default11";
  private static final float PADDING = 10f;
  private static final float LINE_GAP = 3f;
  private static final float LABEL_HEIGHT =
      Math.max(14f, UiLogicalFontV1.visualLineHeight(LABEL_FONT));
  private static final float VALUE_HEIGHT =
      Math.max(22f, UiLogicalFontV1.visualLineHeight(VALUE_FONT));
  private static final float CAPTION_HEIGHT =
      Math.max(14f, UiLogicalFontV1.visualLineHeight(CAPTION_FONT));

  /**
   * 迷你趋势至少需要 60 个真实日样本才允许绘制。
   *
   * <p>样本过少时任何微小噪声都会被拉满整个小槽，视觉上会变成明显的陡折线。生产者复用 该阈值决定是否输出 {@code SPARKLINE} 视觉，避免内容层声明有图而渲染层静默隐藏。
   */
  public static final int MIN_RENDERABLE_SPARKLINE_POINTS = 60;

  /**
   * 趋势输入与展示窗口共享的上限：720 个日样本，对应两个 360 日游戏年。
   *
   * <p>生产者按此窗口取数，内容模型按同一上限复制校验，视图再把长序列压到固定控制点预算； 三处共用一个常量，避免窗口悄悄扩大后内容模型开始拒绝真实序列，或模型放宽上限而 Presenter
   * 仍只提供短历史。
   */
  public static final int MAX_RENDERABLE_SPARKLINE_POINTS = UiSparklineDataV1.MAX_INPUT_POINTS;

  private static final int MAX_SPARKLINE_CONTROL_POINTS = 24;
  private static final float MIN_SPARKLINE_RELATIVE_RANGE = 0.015f;
  private static final float SPARKLINE_VERTICAL_PADDING_RATIO = 0.08f;
  private static final float MIN_SPARKLINE_CARD_WIDTH = 210f;
  // 指标卡高度必须容纳三行真实字形带和两处行距，不能继续写死 68px 后把标签/数值裁掉。
  private static final int CARD_HEIGHT =
      (int)
          Math.ceil(
              PADDING * 2f + LABEL_HEIGHT + LINE_GAP + VALUE_HEIGHT + LINE_GAP + CAPTION_HEIGHT);

  /** 单个指标卡的不可变展示值；走势为空时卡片保持纯文字布局。 */
  public static final class MetricV1 {
    private final String label;
    private final String value;
    private final String caption;
    private final int toneArgb;
    private final float[] sparkline;

    public MetricV1(String label, String value, String caption, int toneArgb) {
      this(label, value, caption, toneArgb, new float[0]);
    }

    /**
     * 创建带可选真实走势的指标卡。
     *
     * <p>sparkline 只接受 2..720 个有限点；展示层至少要有 60 个真实日样本、相对波动大于 1.5% 且卡片宽度足够时才绘制，避免短序列和微小噪声被放大成陡折线。
     */
    public MetricV1(String label, String value, String caption, int toneArgb, float... sparkline) {
      this.label = requireText(label, "label");
      this.value = requireText(value, "value");
      this.caption = caption == null ? "" : caption.trim();
      this.toneArgb = toneArgb;
      this.sparkline = UiSparklineDataV1.copy(sparkline, "metric sparkline");
    }

    public String label() {
      return label;
    }

    public String value() {
      return value;
    }

    public String caption() {
      return caption;
    }

    public int toneArgb() {
      return toneArgb;
    }

    public float[] sparkline() {
      return sparkline.length == 0 ? new float[0] : sparkline.clone();
    }
  }

  private final int preferredWidth;
  private final List<MetricCard> cards;
  private final Grid grid;

  public MetricStripViewV1(int preferredWidth, List<MetricV1> metrics) {
    super(styleFor(preferredWidth, metrics));
    if (preferredWidth <= 0) {
      throw new IllegalArgumentException("metric strip reference width must be positive");
    }
    if (metrics == null || metrics.isEmpty()) {
      throw new IllegalArgumentException("metric strip requires at least one metric");
    }
    this.preferredWidth = preferredWidth;
    int columns = columnCount(preferredWidth, metrics.size());
    int rows = (metrics.size() + columns - 1) / columns;
    UiTheme.Colors colors = UiTheme.defaults().colors();
    List<MetricCard> createdCards = new ArrayList<MetricCard>(metrics.size());
    List<UiNode> cardNodes = new ArrayList<UiNode>(metrics.size());
    for (MetricV1 rawMetric : metrics) {
      MetricV1 metric = Objects.requireNonNull(rawMetric, "metric");
      MetricCard card = new MetricCard(metric, colors);
      createdCards.add(card);
      cardNodes.add(card);
    }
    cards = Collections.unmodifiableList(createdCards);
    List<GridTrack> columnTracks = new ArrayList<GridTrack>(columns);
    for (int index = 0; index < columns; index++) {
      columnTracks.add(GridTrack.weight(1f).min(Math.min(140, preferredWidth / columns)));
    }
    List<GridTrack> rowTracks = new ArrayList<GridTrack>(rows);
    for (int index = 0; index < rows; index++) {
      rowTracks.add(GridTrack.weight(1f).min(CARD_HEIGHT));
    }
    grid =
        new Grid(
            UiStyle.of().fillWidth(true).fillHeight(true).gap(6),
            columnTracks,
            rowTracks,
            cardNodes.toArray(new UiNode[0]));
    addChild(grid);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth, desiredHeight());
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    UiLayoutPass.layoutChild(grid, assignedBounds, context);
  }

  @Override
  public void paint(UiRenderContext context) {
    Objects.requireNonNull(context, "context");
    UiTheme.Colors colors = context.theme().colors();
    for (MetricCard card : cards) {
      UiRect rect = card.bounds();
      if (!rect.isPositive()) {
        continue;
      }
      float radius = Math.min(10f, Math.min(rect.width(), rect.height()) * 0.5f);
      // 同组指标卡共用同一块实体装甲板与中性表面，不再按奇偶混色，也不追加 flat 描边；
      // 让数值与真实走势决定注意力，同时靠统一厚度和别的白色面板区分层级。
      UiRoundedGlassPaintV1.fillPanel(context, rect, colors.surface(), 1f, radius);
    }
    super.paint(context);
  }

  private int desiredHeight() {
    int columns = columnCount(preferredWidth, cards.size());
    int rows = (cards.size() + columns - 1) / columns;
    return rows * CARD_HEIGHT + Math.max(0, rows - 1) * 6;
  }

  private static UiStyle styleFor(int preferredWidth, List<MetricV1> metrics) {
    if (preferredWidth <= 0) {
      throw new IllegalArgumentException("metric strip reference width must be positive");
    }
    if (metrics == null || metrics.isEmpty()) {
      throw new IllegalArgumentException("metric strip requires at least one metric");
    }
    int columns = columnCount(preferredWidth, metrics.size());
    int rows = (metrics.size() + columns - 1) / columns;
    return UiStyle.of().fillWidth(true).height(rows * CARD_HEIGHT + Math.max(0, rows - 1) * 6);
  }

  private static int columnCount(int preferredWidth, int metricCount) {
    int availableColumns = Math.max(1, preferredWidth / 165);
    return Math.max(1, Math.min(Math.min(4, metricCount), availableColumns));
  }

  private static String requireText(String value, String label) {
    String checked = Objects.requireNonNull(value, label).trim();
    if (checked.isEmpty()) {
      throw new IllegalArgumentException(label + " must not be blank");
    }
    return checked;
  }

  /**
   * 把真实历史压成平滑且不越界的展示采样。
   *
   * <p>先把最多 720 个日样本按等宽时间桶取均值压到 24 个控制点，再做两次 Chaikin 圆角切割。旧 12 控制点配置会把两年趋势压成少数折角，60
   * 天输入窗口又只能看到局部噪声；24 点既保留跨年走势，又让最终结果精确落在 96 个采样点、95 条线段，不会把原始 720 点逐点提交。点数不足 60 或相对波动不足 1.5%
   * 时返回空数组，卡片自动退回静态布局；结果在构造期一次算完，paint 热路径不再分配数组。
   */
  static float[] normalizeSparkline(float[] source) {
    if (source.length < MIN_RENDERABLE_SPARKLINE_POINTS) {
      return new float[0];
    }
    // 用 double 累计极值与跨度：输入虽然已保证有限，但两个 Float.MAX_VALUE 相减会在 float
    // 中溢出为 Infinity，继而把归一化结果污染成 NaN；展示层必须在坏几何生成前失败关闭。
    double minimum = Double.POSITIVE_INFINITY;
    double maximum = Double.NEGATIVE_INFINITY;
    for (float value : source) {
      double widened = value;
      minimum = Math.min(minimum, widened);
      maximum = Math.max(maximum, widened);
    }
    double span = maximum - minimum;
    double magnitude = Math.max(Math.abs(minimum), Math.abs(maximum));
    double minimumVisibleSpan = Math.max(1.0e-6d, magnitude * MIN_SPARKLINE_RELATIVE_RANGE);
    if (!(span >= minimumVisibleSpan)) {
      return new float[0];
    }
    float[] control = aggregateSparkline(source, MAX_SPARKLINE_CONTROL_POINTS);
    float[] normalized = new float[control.length];
    for (int index = 0; index < control.length; index++) {
      float ratio = (float) ((control[index] - minimum) / span);
      normalized[index] =
          SPARKLINE_VERTICAL_PADDING_RATIO + ratio * (1f - SPARKLINE_VERTICAL_PADDING_RATIO * 2f);
    }
    return chaikin(chaikin(normalized));
  }

  /**
   * 将已归一化走势映射为槽内线段；与指标条卡槽采用相同的 5px 内边距和坐标公式。
   *
   * <p>结果只在布局阶段生成一次并由 retained 节点缓存，paint 热路径不再构造线段对象。
   */
  static List<UiRenderContext.LineSegment> buildSparklineSegments(
      float[] normalizedSparkline, UiRect sparklineBounds) {
    if (normalizedSparkline == null
        || normalizedSparkline.length < 2
        || sparklineBounds == null
        || !sparklineBounds.isPositive()) {
      return Collections.emptyList();
    }
    float left = sparklineBounds.x() + 5f;
    float right = Math.max(left + 1f, sparklineBounds.right() - 5f);
    float top = sparklineBounds.y() + 5f;
    float bottom = Math.max(top + 1f, sparklineBounds.bottom() - 5f);
    List<UiRenderContext.LineSegment> segments =
        new ArrayList<UiRenderContext.LineSegment>(normalizedSparkline.length - 1);
    float previousX = left;
    float previousY = bottom - normalizedSparkline[0] * (bottom - top);
    for (int index = 1; index < normalizedSparkline.length; index++) {
      float ratio = index / (float) (normalizedSparkline.length - 1);
      float x = left + (right - left) * ratio;
      float y = bottom - normalizedSparkline[index] * (bottom - top);
      segments.add(new UiRenderContext.LineSegment(previousX, previousY, x, y));
      previousX = x;
      previousY = y;
    }
    return Collections.unmodifiableList(segments);
  }

  /**
   * 以无边框、单主线的统一视觉绘制迷你趋势，并在末端沿切线方向画出箭头。
   *
   * <p>防复发：不要在 28px 小槽叠三层半透明线和末端光晕，这会把相邻折点糊成一团且看不出 方向。当前只保留一条 2.2px 实线和两条箭头翼线：颜色由起止净变化决定，箭头提供第二个
   * 非颜色方向通道。热路径只复用布局阶段线段，不创建集合；起点小圆点标示时间轴左端， 不用大光晕占用数据区域。
   */
  static void paintSparkline(
      UiRenderContext context, List<UiRenderContext.LineSegment> segments, int color) {
    if (context == null || segments == null || segments.isEmpty()) {
      return;
    }
    int readable = context.theme().colors().readableText(color, context.theme().colors().surface());
    context.drawLines(segments, readable, 2.2f, 0.98f);
    UiRenderContext.LineSegment last = segments.get(segments.size() - 1);
    float deltaX = 0f;
    float deltaY = 0f;
    float length = 0f;
    // 最后一个交易日横盘时，末端采样会退化成长度为零的线段。若只读最后一段，
    // 真实走势明明存在却不会画方向箭头；因此倒序寻找最后一段非零切线，箭头尖端仍落在真实末点。
    for (int index = segments.size() - 1; index >= 0; index--) {
      UiRenderContext.LineSegment candidate = segments.get(index);
      deltaX = candidate.x2() - candidate.x1();
      deltaY = candidate.y2() - candidate.y1();
      length = (float) Math.hypot(deltaX, deltaY);
      if (length > 0.001f) {
        break;
      }
    }
    if (length > 0.001f) {
      float unitX = deltaX / length;
      float unitY = deltaY / length;
      float endX = last.x2();
      float endY = last.y2();
      float baseX = endX - unitX * 6f;
      float baseY = endY - unitY * 6f;
      float wingX = -unitY * 3.1f;
      float wingY = unitX * 3.1f;
      context.drawLine(baseX + wingX, baseY + wingY, endX, endY, readable, 2.2f, 0.98f);
      context.drawLine(baseX - wingX, baseY - wingY, endX, endY, readable, 2.2f, 0.98f);
    }
    UiRenderContext.LineSegment first = segments.get(0);
    UiRoundedGlassPaintV1.fillCircle(context, first.x1(), first.y1(), 2.0f, readable, 0.96f);
  }

  /**
   * 按整段真实序列的起止净变化选择涨跌色，并映射到当前主题与 LunaLib 方向约定。
   *
   * <p>旧颜色来自卡片文字 tone：即使序列从 100 跌到 80，只要 caption 仍是 “Session” 主题蓝， 折线就会画成蓝色。现在先比较源序列首尾值，再调用 {@link
   * UiTheme.Colors#directionalText} 保证浅深背景都达到对比度；首尾持平才回退到焦点蓝。该方法只做展示映射，不修改业务数值。
   */
  static int sparklineSeriesColor(float[] source, UiTheme.Colors colors) {
    UiTheme.Colors checkedColors = Objects.requireNonNull(colors, "colors");
    if (source == null || source.length < 2) {
      return checkedColors.focus();
    }
    double delta = (double) source[source.length - 1] - (double) source[0];
    if (delta > 0d) {
      return checkedColors.directionalText(UiSemanticToneV1.POSITIVE, checkedColors.surface());
    }
    if (delta < 0d) {
      return checkedColors.directionalText(UiSemanticToneV1.NEGATIVE, checkedColors.surface());
    }
    return checkedColors.readableText(checkedColors.focus(), checkedColors.surface());
  }

  /**
   * 把输入按连续时间桶求均值，而不是隔点抽样。
   *
   * <p>隔点抽样会保留单日尖峰和偶然极值，在窄槽里看起来像抖动；等宽桶均值仍然只使用真实 序列，并保持时间顺序、端到端趋势和固定控制点预算。每个桶至少包含一个输入点。
   */
  private static float[] aggregateSparkline(float[] source, int maximumPoints) {
    if (source.length <= maximumPoints) {
      return source.clone();
    }
    int bucketCount = Math.min(maximumPoints, source.length);
    float[] aggregated = new float[bucketCount];
    for (int bucket = 0; bucket < bucketCount; bucket++) {
      int start = bucket * source.length / bucketCount;
      int end = (bucket + 1) * source.length / bucketCount;
      end = Math.max(start + 1, end);
      // 先扩成 double 求和，避免 720 个同号大浮点样本在中间步骤溢出成 Infinity。
      double sum = 0d;
      for (int index = start; index < end; index++) {
        sum += source[index];
      }
      aggregated[bucket] = (float) (sum / (end - start));
    }
    return aggregated;
  }

  private static float[] chaikin(float[] source) {
    if (source.length < 2) {
      return source.clone();
    }
    float[] smoothed = new float[source.length * 2];
    smoothed[0] = source[0];
    int output = 1;
    for (int index = 0; index < source.length - 1; index++) {
      float current = source[index];
      float next = source[index + 1];
      smoothed[output++] = current * 0.75f + next * 0.25f;
      smoothed[output++] = current * 0.25f + next * 0.75f;
    }
    smoothed[output] = source[source.length - 1];
    return smoothed;
  }

  /**
   * 单张指标卡：文字占据左侧，右侧安全区仅在有足够真实走势时绘制平滑迷你趋势图。
   *
   * <p>所有平滑采样和线段坐标在构造/布局阶段确定，paint 热路径只按当前主题取色并提交顶点。
   */
  private static final class MetricCard extends UiContainer {
    private final Text label;
    private final Text value;
    private final Text caption;
    private final float[] sparkline;
    private final float[] normalizedSparkline;
    private final int toneArgb;
    private UiRect sparklineBounds = UiRect.EMPTY;
    private List<UiRenderContext.LineSegment> sparklineSegments =
        Collections.<UiRenderContext.LineSegment>emptyList();

    private MetricCard(MetricV1 metric, UiTheme.Colors colors) {
      super(UiStyle.of().fillWidth(true).fillHeight(true));
      toneArgb = metric.toneArgb();
      label =
          new Text(
              UiStyle.of(),
              metric.label(),
              // 字体键自身决定像素字号，第二个参数只决定行高。
              UiTextStyle.singleLine(LABEL_FONT, (int) LABEL_HEIGHT).ellipsize(true),
              colors.mutedText(),
              1f);
      value =
          new Text(
              UiStyle.of(),
              metric.value(),
              UiTextStyle.singleLine(VALUE_FONT, (int) VALUE_HEIGHT).ellipsize(true),
              toneArgb,
              1f);
      caption =
          metric.caption().isEmpty()
              ? null
              : new Text(
                  UiStyle.of(),
                  metric.caption(),
                  UiTextStyle.singleLine(CAPTION_FONT, (int) CAPTION_HEIGHT).ellipsize(true),
                  colors.mutedText(),
                  1f);
      sparkline = metric.sparkline();
      normalizedSparkline = normalizeSparkline(sparkline);
      addChild(label);
      addChild(value);
      if (caption != null) {
        addChild(caption);
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public MeasureResult measure(
        MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 160, CARD_HEIGHT);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      float x = assignedBounds.x() + PADDING;
      float y = assignedBounds.y();
      float width = Math.max(1f, assignedBounds.width() - PADDING * 2f);
      float height = Math.max(1f, assignedBounds.height());
      boolean hasSparkline =
          normalizedSparkline.length > 0 && assignedBounds.width() >= MIN_SPARKLINE_CARD_WIDTH;
      float sparkWidth =
          hasSparkline ? Math.max(84f, Math.min(136f, Math.round(width * 0.42f))) : 0f;
      // 删除右上暖色角块后，原先被角块占用的宽度全部归还给标签和数值，长中文不再贴着装饰裁断。
      float textWidth = Math.max(1f, width - (hasSparkline ? sparkWidth + 8f : 0f));
      float contentHeight =
          LABEL_HEIGHT
              + LINE_GAP
              + VALUE_HEIGHT
              + (caption == null ? 0f : LINE_GAP + CAPTION_HEIGHT);
      float top = y + Math.max(PADDING, Math.round((height - contentHeight) * 0.5f));
      UiLayoutPass.layoutChild(label, UiRect.of(x, top, textWidth, LABEL_HEIGHT), context);
      float valueTop = top + LABEL_HEIGHT + LINE_GAP;
      UiLayoutPass.layoutChild(value, UiRect.of(x, valueTop, textWidth, VALUE_HEIGHT), context);
      if (caption != null) {
        UiLayoutPass.layoutChild(
            caption,
            UiRect.of(x, valueTop + VALUE_HEIGHT + LINE_GAP, textWidth, CAPTION_HEIGHT),
            context);
      }
      if (hasSparkline) {
        float sparkX = assignedBounds.right() - PADDING - sparkWidth;
        float sparkY = y + Math.max(PADDING, Math.round((height - 28f) * 0.5f));
        float sparkHeight = Math.max(1f, Math.min(28f, height - PADDING * 2f));
        sparklineBounds = UiRect.of(sparkX, sparkY, sparkWidth, sparkHeight);
        rebuildSparklineGeometry();
      } else {
        sparklineBounds = UiRect.EMPTY;
        sparklineSegments = Collections.emptyList();
      }
    }

    /** 布局阶段一次性建立平滑曲线线段，避免每帧绘制时构造集合。 */
    private void rebuildSparklineGeometry() {
      sparklineSegments = buildSparklineSegments(normalizedSparkline, sparklineBounds);
    }

    @Override
    public void paint(UiRenderContext context) {
      UiTheme.Colors colors = context.theme().colors();
      if (!sparklineSegments.isEmpty() && sparklineBounds.isPositive()) {
        paintSparkline(context, sparklineSegments, sparklineSeriesColor(sparkline, colors));
      }
      super.paint(context);
    }
  }
}
