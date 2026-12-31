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
     * <p>sparkline 只接受 2..64 个有限点；空数组表示数据源没有可用历史，视图不会补假曲线。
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
    if (source.length < 2 || source.length > 64) {
      throw new IllegalArgumentException(label + " must contain 2 to 64 points");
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
   * 单张指标卡：文字占据左侧，右侧安全区仅在有真实走势时绘制折线。
   *
   * <p>折线使用固定数量的顺序线段绘制，所有点坐标在布局阶段确定，paint 热路径不分配集合。
   */
  private static final class MetricCard extends UiContainer {
    private final Text label;
    private final Text value;
    private final Text caption;
    private final float[] sparkline;
    private final float sparkMin;
    private final float sparkMax;
    private final int toneArgb;
    private UiRect sparklineBounds = UiRect.EMPTY;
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
      float minimum = Float.POSITIVE_INFINITY;
      float maximum = Float.NEGATIVE_INFINITY;
      for (float point : sparkline) {
        minimum = Math.min(minimum, point);
        maximum = Math.max(maximum, point);
      }
      sparkMin = minimum;
      sparkMax = maximum;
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
      boolean hasSparkline = sparkline.length >= 2;
      // 真实走势线已经占据右侧数据安全区，此时不再叠加纯装饰切面，避免两层图形争抢同一角落。
      cornerFacet =
          MetricCornerFacetV1.layout(
              assignedBounds,
              Math.min(10f, Math.min(assignedBounds.width(), assignedBounds.height()) * 0.5f),
              !hasSparkline);
      float sparkWidth =
          hasSparkline
              ? Math.max(42f, Math.min(78f, Math.round(assignedBounds.width() * 0.30f)))
              : 0f;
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
      } else {
        sparklineBounds = UiRect.EMPTY;
      }
    }

    private void paintCornerFacet(UiRenderContext context, UiTheme.Colors colors) {
      cornerFacet.paint(context, colors, colors.surface(), toneArgb);
    }

    @Override
    public void paint(UiRenderContext context) {
      if (sparkline.length >= 2 && sparklineBounds.isPositive()) {
        int color = toneArgb;
        float min = sparkMin;
        float max = sparkMax;
        if (!(max > min)) {
          min -= 1f;
          max += 1f;
        }
        float left = sparklineBounds.x() + 2f;
        float right = sparklineBounds.right() - 2f;
        float top = sparklineBounds.y() + 2f;
        float bottom = sparklineBounds.bottom() - 2f;
        float previousX = left;
        float previousY = pointY(sparkline[0], min, max, top, bottom);
        for (int index = 1; index < sparkline.length; index++) {
          float ratio = index / (float) (sparkline.length - 1);
          float x = left + (right - left) * ratio;
          float y = pointY(sparkline[index], min, max, top, bottom);
          context.drawLine(previousX, previousY, x, y, color, 1.6f, 0.9f);
          previousX = x;
          previousY = y;
        }
        UiRoundedGlassPaintV1.fillCircle(context, previousX, previousY, 2.1f, color, 0.96f);
      }
      super.paint(context);
    }

    private static float pointY(float point, float min, float max, float top, float bottom) {
      float ratio = (point - min) / (max - min);
      return bottom - Math.max(0f, Math.min(1f, ratio)) * (bottom - top);
    }
  }
}
