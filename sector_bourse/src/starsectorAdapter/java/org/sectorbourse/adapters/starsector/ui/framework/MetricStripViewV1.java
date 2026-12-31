/*
 * 职责：把一至多个只读“标签/数值/说明/可选真实走势”指标块排成自适应圆角卡片条。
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
  private static final String VALUE_FONT = "default20bold";
  private static final String CAPTION_FONT = "default11";
  private static final float PADDING = 8f;
  private static final float LINE_GAP = 1f;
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

  private static final int MAX_SPARKLINE_INPUT_POINTS = 256;
  private static final int MAX_SPARKLINE_CONTROL_POINTS = 12;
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
     * <p>sparkline 只接受 2..256 个有限点；展示层至少要有 60 个真实日样本、相对波动大于 1.5% 且卡片宽度足够时才绘制，避免短序列和微小噪声被放大成陡折线。
     */
    public MetricV1(String label, String value, String caption, int toneArgb, float... sparkline) {
      this.label = requireText(label, "label");
      this.value = requireText(value, "value");
      this.caption = caption == null ? "" : caption.trim();
      this.toneArgb = toneArgb;
      this.sparkline = copySparkline(sparkline, "metric sparkline");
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
      // 同组指标卡共用同一中性表面；不再按奇偶混入不同底色，让数值与真实走势决定注意力。
      UiRoundedGlassPaintV1.fillPanel(context, rect, colors.surface(), 1f, radius);
      card.paintCornerFacet(context, colors);
      UiRoundedGlassPaintV1.outlinePanel(context, rect, colors.border(), 0.34f, 1f, radius);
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

  private static float[] copySparkline(float[] source, String label) {
    if (source == null || source.length == 0) {
      return new float[0];
    }
    if (source.length < 2 || source.length > MAX_SPARKLINE_INPUT_POINTS) {
      throw new IllegalArgumentException(label + " must contain 2 to 256 points");
    }
    float[] copy = new float[source.length];
    for (int index = 0; index < source.length; index++) {
      float value = source[index];
      if (!Float.isFinite(value)) {
        throw new IllegalArgumentException(label + " contains a non-finite value");
      }
      copy[index] = value;
    }
    return copy;
  }

  /**
   * 把真实历史压成平滑且不越界的展示采样。
   *
   * <p>先把长序列按等宽时间桶取均值压到最多 12 个控制点，再做两次 Chaikin 圆角切割。桶均值 能压低单日噪声，圆角凸组合不会在真实价格之外制造虚假尖峰；纵向保留 8% 上下安全带，
   * 避免曲线顶到槽边。点数不足 60 或相对波动不足 1.5% 时返回空数组，卡片自动退回静态切角。 结果在构造期一次算完，paint 热路径不再分配数组。
   */
  private static float[] normalizeSparkline(float[] source) {
    if (source.length < MIN_RENDERABLE_SPARKLINE_POINTS) {
      return new float[0];
    }
    float minimum = Float.POSITIVE_INFINITY;
    float maximum = Float.NEGATIVE_INFINITY;
    for (float value : source) {
      minimum = Math.min(minimum, value);
      maximum = Math.max(maximum, value);
    }
    float span = maximum - minimum;
    float magnitude = Math.max(Math.abs(minimum), Math.abs(maximum));
    float minimumVisibleSpan = Math.max(1.0e-6f, magnitude * MIN_SPARKLINE_RELATIVE_RANGE);
    if (!(span >= minimumVisibleSpan)) {
      return new float[0];
    }
    float[] control = aggregateSparkline(source, MAX_SPARKLINE_CONTROL_POINTS);
    float[] normalized = new float[control.length];
    for (int index = 0; index < control.length; index++) {
      float ratio = (control[index] - minimum) / span;
      normalized[index] =
          SPARKLINE_VERTICAL_PADDING_RATIO + ratio * (1f - SPARKLINE_VERTICAL_PADDING_RATIO * 2f);
    }
    return chaikin(chaikin(normalized));
  }

  /**
   * 供账户等 retained 指标卡复用的列表入口：沿用同一 60 点、1.5% 波动门槛、时间桶均值与 双层 Chaikin 平滑。
   *
   * <p>任意点为空、非有限或点数不足 60 时返回空数组，调用方自动退回静态背景，不补造走势。
   */
  static float[] normalizeSparkline(List<Float> source) {
    if (source == null || source.size() < MIN_RENDERABLE_SPARKLINE_POINTS) {
      return new float[0];
    }
    float[] values = new float[source.size()];
    for (int index = 0; index < source.size(); index++) {
      Float point = source.get(index);
      if (point == null || !Float.isFinite(point.floatValue())) {
        return new float[0];
      }
      values[index] = point.floatValue();
    }
    return normalizeSparkline(values);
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
   * 以无边框、径向柔化的统一视觉绘制迷你趋势。
   *
   * <p>趋势直接落在卡片中性表面上，不再套一个小描边框；三层逐渐收窄的线分别承担柔光、 过渡和主线，末端用外晕加实心圆点收尾。所有几何与颜色由调用方按当前主题传入，热路径
   * 只提交已有线段，不创建新对象。颜色仍需按真实主线底色校正对比度，保证浅深主题都清晰。
   */
  static void paintSparkline(
      UiRenderContext context,
      List<UiRenderContext.LineSegment> segments,
      UiRect bounds,
      float lastY,
      int color) {
    if (segments == null || segments.isEmpty() || bounds == null || !bounds.isPositive()) {
      return;
    }
    int readable = context.theme().colors().readableText(color, context.theme().colors().surface());
    context.drawLines(segments, readable, 5.2f, 0.07f);
    context.drawLines(segments, readable, 3.2f, 0.15f);
    context.drawLines(segments, readable, 1.9f, 0.95f);
    float lastX = Math.max(bounds.x() + 5f, bounds.right() - 5f);
    UiRoundedGlassPaintV1.fillCircle(context, lastX, lastY, 4.2f, readable, 0.16f);
    UiRoundedGlassPaintV1.fillCircle(context, lastX, lastY, 2.1f, readable, 1f);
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
      float sum = 0f;
      for (int index = start; index < end; index++) {
        sum += source[index];
      }
      aggregated[bucket] = sum / (end - start);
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
    private float sparklineLastY;
    private MetricCornerFacetV1 cornerFacet = MetricCornerFacetV1.empty();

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
      // 真实走势线已经占据右侧数据安全区，此时不再叠加纯装饰切面，避免两层图形争抢同一角落。
      cornerFacet =
          MetricCornerFacetV1.layout(
              assignedBounds,
              Math.min(10f, Math.min(assignedBounds.width(), assignedBounds.height()) * 0.5f),
              !hasSparkline);
      float sparkWidth =
          hasSparkline ? Math.max(84f, Math.min(136f, Math.round(width * 0.42f))) : 0f;
      float facetReserve = cornerFacet.reservedWidth();
      float textWidth = Math.max(1f, width - (hasSparkline ? sparkWidth + 8f : 0f) - facetReserve);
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
        sparklineLastY = 0f;
      }
    }

    /** 布局阶段一次性建立平滑曲线线段，避免每帧绘制时构造集合。 */
    private void rebuildSparklineGeometry() {
      sparklineSegments = buildSparklineSegments(normalizedSparkline, sparklineBounds);
      if (sparklineSegments.isEmpty()) {
        sparklineLastY = 0f;
        return;
      }
      float top = sparklineBounds.y() + 5f;
      float bottom = Math.max(top + 1f, sparklineBounds.bottom() - 5f);
      sparklineLastY =
          bottom - normalizedSparkline[normalizedSparkline.length - 1] * (bottom - top);
    }

    private void paintCornerFacet(UiRenderContext context, UiTheme.Colors colors) {
      cornerFacet.paint(context, colors);
    }

    @Override
    public void paint(UiRenderContext context) {
      UiTheme.Colors colors = context.theme().colors();
      if (!sparklineSegments.isEmpty() && sparklineBounds.isPositive()) {
        paintSparkline(
            context, sparklineSegments, sparklineBounds, sparklineLastY, sparklineColor(colors));
      }
      super.paint(context);
    }

    /** 走势线优先沿用涨跌语义色；中性指标统一走主题焦点蓝，并再次按实际槽底色校正对比度。 */
    private int sparklineColor(UiTheme.Colors colors) {
      int preferred;
      if (toneArgb == colors.positive()) {
        preferred = colors.positive();
      } else if (toneArgb == colors.negative()) {
        preferred = colors.negative();
      } else if (toneArgb == colors.warning()) {
        preferred = colors.warning();
      } else {
        preferred = colors.focus();
      }
      return colors.readableText(preferred, colors.surfaceAlternate());
    }
  }
}
