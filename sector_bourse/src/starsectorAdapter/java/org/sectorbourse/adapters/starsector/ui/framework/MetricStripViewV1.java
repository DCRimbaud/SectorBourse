/*
 * 职责：把一至多个只读“标签/数值/说明”指标块排成自适应的圆角卡片条。
 * 边界：只使用调用方已格式化好的文本和语义色，不读取快照、不计算业务数值、不承载点击动作。
 * 失败语义：空指标、空标签/数值或非正参考宽度在构造期拒绝；行数按内容自然增长，不设业务上限。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 账户、观景台和后续只读页面共用的紧凑指标卡条。 */
public final class MetricStripViewV1 extends UiContainer {
  /** 单个指标卡的不可变展示值；颜色使用当前主题或调用方已解析的 ARGB。 */
  public static final class MetricV1 {
    private final String label;
    private final String value;
    private final String caption;
    private final int toneArgb;

    public MetricV1(String label, String value, String caption, int toneArgb) {
      this.label = requireText(label, "label");
      this.value = requireText(value, "value");
      this.caption = caption == null ? "" : caption.trim();
      this.toneArgb = toneArgb;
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
  }

  private final int preferredWidth;
  private final List<Column> cards;
  private final List<Integer> tones;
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
    List<Column> createdCards = new ArrayList<Column>(metrics.size());
    List<Integer> createdTones = new ArrayList<Integer>(metrics.size());
    List<UiNode> cardNodes = new ArrayList<UiNode>(metrics.size());
    for (MetricV1 rawMetric : metrics) {
      MetricV1 metric = Objects.requireNonNull(rawMetric, "metric");
      List<UiNode> children = new ArrayList<UiNode>(3);
      children.add(
          new Text(
              UiStyle.of().fillWidth(true),
              metric.label(),
              UiTextStyle.singleLine("default", 12).ellipsize(true),
              colors.mutedText(),
              1f));
      children.add(
          new Text(
              UiStyle.of().fillWidth(true),
              metric.value(),
              UiTextStyle.singleLine("default", 20).ellipsize(true),
              metric.toneArgb(),
              1f));
      if (!metric.caption().isEmpty()) {
        children.add(
            new Text(
                UiStyle.of().fillWidth(true),
                metric.caption(),
                UiTextStyle.singleLine("default", 11).ellipsize(true),
                colors.mutedText(),
                1f));
      }
      Column card =
          new Column(
              UiStyle.of().fillWidth(true).fillHeight(true).padding(10).gap(1),
              children.toArray(new UiNode[0]));
      createdCards.add(card);
      createdTones.add(Integer.valueOf(metric.toneArgb()));
      cardNodes.add(card);
    }
    cards = Collections.unmodifiableList(createdCards);
    tones = Collections.unmodifiableList(createdTones);
    List<GridTrack> columnTracks = new ArrayList<GridTrack>(columns);
    for (int index = 0; index < columns; index++) {
      columnTracks.add(GridTrack.weight(1f).min(Math.min(140, preferredWidth / columns)));
    }
    List<GridTrack> rowTracks = new ArrayList<GridTrack>(rows);
    for (int index = 0; index < rows; index++) {
      rowTracks.add(GridTrack.weight(1f).min(58));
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
    for (int index = 0; index < cards.size(); index++) {
      Column card = cards.get(index);
      UiRect rect = card.bounds();
      if (!rect.isPositive()) {
        continue;
      }
      float radius = Math.min(10f, Math.min(rect.width(), rect.height()) * 0.5f);
      UiRoundedGlassPaintV1.fillPanel(context, rect, colors.surface(), 0.92f, radius);
      UiRoundedGlassPaintV1.outlinePanel(context, rect, colors.border(), 0.42f, 1f, radius);
      context.fillRounded(
          UiRect.of(rect.x() + 10f, rect.y() + 1f, Math.min(28f, rect.width() - 20f), 2f),
          1f,
          currentTone(index),
          0.92f);
    }
    super.paint(context);
  }

  private int currentTone(int index) {
    return tones.get(index).intValue();
  }

  private int desiredHeight() {
    int columns = columnCount(preferredWidth, cards.size());
    int rows = (cards.size() + columns - 1) / columns;
    return rows * 64 + Math.max(0, rows - 1) * 6;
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
    return UiStyle.of().fillWidth(true).height(rows * 64 + Math.max(0, rows - 1) * 6);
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
}
