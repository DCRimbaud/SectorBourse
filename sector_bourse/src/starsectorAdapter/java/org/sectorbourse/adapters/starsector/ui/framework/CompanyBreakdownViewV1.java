/*
 * 职责：把经营资产、财务和股东股本三种分栏内容渲染成统一的生产 retained 页面。
 * 数据流：Header、指标条、进度面板、证据面板、明细列表和摘要面板全部读取同一 BreakdownBlockV1。
 * 不变量：顶部指标与左侧明细、右侧摘要使用同一业务快照；进度只绘制调用方已归一化的比例和读数。
 * 边界：不读取公司模型、不计算财务、不把缺失历史伪装成季度序列；宽屏分栏、窄屏按阅读顺序纵排。
 * 失败语义：非法尺寸/空内容在构造期拒绝；空行集合由业务层提供明确 N/A 或空状态文案。
 */
package org.sectorbourse.adapters.starsector.ui.framework;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/** 公司研究页经营/财务/股东分栏内容的共享视图。 */
final class CompanyBreakdownViewV1 extends UiContainer {
  private static final int GAP = 10;
  private static final int RADIUS = 9;
  private static final int PADDING = 14;
  private static final int WIDE_MIN_WIDTH = 620;

  private final int preferredWidth;
  private final int preferredHeight;
  private final HeaderPanel header;
  private final MetricStripViewV1 metrics;
  private final PrimaryPanel primary;
  private final CoveragePanel coverage;
  private final DetailPanel details;
  private final SummaryPanel summary;

  CompanyBreakdownViewV1(
      int preferredWidth, int preferredHeight, CompanyResearchContentV1.BreakdownBlockV1 content) {
    super(UiStyle.of().fillWidth(true));
    if (preferredWidth <= 0 || preferredHeight <= 0) {
      throw new IllegalArgumentException("company breakdown requires positive size");
    }
    this.preferredWidth = preferredWidth;
    this.preferredHeight = preferredHeight;
    Objects.requireNonNull(content, "content");
    UiTheme.Colors colors = UiTheme.defaults().colors();
    List<MetricStripViewV1.MetricV1> metricValues = new ArrayList<MetricStripViewV1.MetricV1>();
    for (CompanyResearchContentV1.MetricV1 metric : content.metrics()) {
      metricValues.add(
          new MetricStripViewV1.MetricV1(
              metric.label(), metric.value(), metric.caption(), metric.tone().argb(colors)));
    }
    header = new HeaderPanel(content.title(), content.subtitle());
    metrics = new MetricStripViewV1(Math.max(1, preferredWidth - 4), metricValues);
    primary = new PrimaryPanel(content.primaryTitle(), content.primaryRows());
    coverage =
        new CoveragePanel(
            content.coverageTitle(),
            content.coverageChips(),
            content.coverageNote(),
            content.coverageProgress(),
            content.coverageValue());
    details = new DetailPanel(content.detailTitle(), content.detailRows());
    summary = new SummaryPanel(content.summaryTitle(), content.summaryRows());
    addChild(header);
    addChild(metrics);
    addChild(primary);
    addChild(coverage);
    addChild(details);
    addChild(summary);
  }

  @Override
  public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
    return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
  }

  @Override
  public MeasureResult measure(
      MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
    int width =
        widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED
            ? preferredWidth
            : Math.max(1, widthSpec.size());
    return UiSizing.resolve(style(), widthSpec, heightSpec, preferredWidth, desiredHeight(width));
  }

  private int desiredHeight(int width) {
    int metricsHeight =
        metrics
            .measure(MeasureSpec.exactly(Math.max(1, width - 4)), MeasureSpec.unspecified())
            .height();
    if (width < WIDE_MIN_WIDTH) {
      return 58 + metricsHeight + 86 + 252 + 250 + 240 + GAP * 6;
    }
    return Math.max(720, preferredHeight);
  }

  @Override
  protected void onLayout(UiRect assignedBounds) {
    onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
  }

  @Override
  protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
    int x = Math.round(assignedBounds.x());
    int y = Math.round(assignedBounds.y());
    int width = Math.max(1, Math.round(assignedBounds.width()));
    int height = Math.max(1, Math.round(assignedBounds.height()));
    if (width < WIDE_MIN_WIDTH) {
      layoutNarrow(x, y, width, context);
      return;
    }
    int headerHeight = 58;
    UiLayoutPass.layoutChild(header, UiRect.of(x, y, width, headerHeight), context);
    int metricY = y + headerHeight + GAP;
    int metricHeight =
        Math.max(
            64,
            Math.min(
                78,
                metrics
                    .measure(
                        MeasureSpec.exactly(Math.max(1, width - 4)),
                        MeasureSpec.unspecified(),
                        context)
                    .height()));
    UiLayoutPass.layoutChild(metrics, UiRect.of(x, metricY, width, metricHeight), context);
    int bodyY = metricY + metricHeight + GAP;
    int bodyHeight = Math.max(420, y + height - bodyY);
    int leftWidth = Math.round((width - GAP) * 0.60f);
    int rightWidth = Math.max(190, width - GAP - leftWidth);
    int topHeight = Math.max(208, Math.min(244, Math.round(bodyHeight * 0.40f)));
    int bottomHeight = Math.max(176, bodyHeight - topHeight - GAP);
    UiLayoutPass.layoutChild(primary, UiRect.of(x, bodyY, leftWidth, topHeight), context);
    UiLayoutPass.layoutChild(
        details, UiRect.of(x, bodyY + topHeight + GAP, leftWidth, bottomHeight), context);
    int rightX = x + leftWidth + GAP;
    int rightTopHeight = Math.max(208, Math.min(236, Math.round(bodyHeight * 0.36f)));
    int rightBottomHeight = Math.max(176, bodyHeight - rightTopHeight - GAP);
    UiLayoutPass.layoutChild(
        coverage, UiRect.of(rightX, bodyY, rightWidth, rightTopHeight), context);
    UiLayoutPass.layoutChild(
        summary,
        UiRect.of(rightX, bodyY + rightTopHeight + GAP, rightWidth, rightBottomHeight),
        context);
  }

  private void layoutNarrow(int x, int y, int width, UiTextMeasureContext context) {
    int cursor = y;
    UiLayoutPass.layoutChild(header, UiRect.of(x, cursor, width, 58), context);
    cursor += 58 + GAP;
    int metricHeight =
        metrics
            .measure(
                MeasureSpec.exactly(Math.max(1, width - 4)), MeasureSpec.unspecified(), context)
            .height();
    UiLayoutPass.layoutChild(metrics, UiRect.of(x, cursor, width, metricHeight), context);
    cursor += metricHeight + GAP;
    UiLayoutPass.layoutChild(primary, UiRect.of(x, cursor, width, 86), context);
    cursor += 86 + GAP;
    UiLayoutPass.layoutChild(details, UiRect.of(x, cursor, width, 252), context);
    cursor += 252 + GAP;
    UiLayoutPass.layoutChild(coverage, UiRect.of(x, cursor, width, 250), context);
    cursor += 250 + GAP;
    UiLayoutPass.layoutChild(summary, UiRect.of(x, cursor, width, 240), context);
  }

  private static final class HeaderPanel extends UiContainer {
    private final Text title;
    private final Text subtitle;

    private HeaderPanel(String titleValue, String subtitleValue) {
      super(UiStyle.of().fillWidth(true));
      UiTheme.Colors colors = UiTheme.defaults().colors();
      title =
          new Text(
              UiStyle.of().fillWidth(true),
              titleValue,
              UiTextStyle.singleLine("insignia15LTaa", 16).ellipsize(true),
              colors.text(),
              1f);
      subtitle =
          new Text(
              UiStyle.of().fillWidth(true),
              subtitleValue,
              UiTextStyle.singleLine("default", 12).ellipsize(true),
              colors.mutedText(),
              1f);
      addChild(title);
      addChild(subtitle);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 360, 58);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + PADDING;
      int y = Math.round(assignedBounds.y()) + 10;
      int w = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
      UiLayoutPass.layoutChild(title, UiRect.of(x, y, w, 20), context);
      UiLayoutPass.layoutChild(subtitle, UiRect.of(x, y + 21, w, 18), context);
    }

    @Override
    public void paint(UiRenderContext context) {
      paintPanelSurface(context, bounds(), context.theme().colors().surfaceAlternate());
      super.paint(context);
    }
  }

  private static final class PrimaryPanel extends UiContainer {
    private final Text title;
    private final List<ProgressLine> rows;

    private PrimaryPanel(String titleValue, List<CompanyResearchContentV1.ProgressItemV1> values) {
      super(UiStyle.of().fillWidth(true));
      title =
          new Text(
              UiStyle.of().fillWidth(true),
              titleValue,
              UiTextStyle.singleLine("insignia15LTaa", 15).ellipsize(true),
              UiTheme.defaults().colors().text(),
              1f);
      List<ProgressLine> created = new ArrayList<ProgressLine>();
      for (CompanyResearchContentV1.ProgressItemV1 value : values) {
        created.add(new ProgressLine(value));
      }
      rows = Collections.unmodifiableList(created);
      addChild(title);
      for (ProgressLine row : rows) {
        addChild(row);
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 420, 220);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + PADDING;
      int y = Math.round(assignedBounds.y()) + PADDING;
      int w = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
      UiLayoutPass.layoutChild(title, UiRect.of(x, y, w, 22), context);
      int cursor = y + 32;
      int available = Math.max(1, rows.size());
      int step =
          Math.max(
              ProgressLine.HEIGHT,
              Math.min(52, (Math.round(assignedBounds.bottom()) - PADDING - cursor) / available));
      for (ProgressLine row : rows) {
        UiLayoutPass.layoutChild(
            row, UiRect.of(x, cursor, w, Math.min(step - 2, ProgressLine.HEIGHT + 6)), context);
        cursor += step;
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      paintPanelSurface(context, bounds(), context.theme().colors().surface());
      super.paint(context);
    }
  }

  private static final class ProgressLine extends UiContainer {
    private static final int HEIGHT = 36;
    private final CompanyResearchContentV1.ProgressItemV1 item;
    private final Text label;
    private final Text value;

    private ProgressLine(CompanyResearchContentV1.ProgressItemV1 item) {
      super(UiStyle.of().fillWidth(true).height(HEIGHT));
      this.item = Objects.requireNonNull(item, "item");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      label =
          new Text(
              UiStyle.weight(0.44f).fillHeight(true),
              item.label(),
              UiTextStyle.singleLine("default", 12).ellipsize(true),
              colors.mutedText(),
              1f);
      value =
          new Text(
              UiStyle.weight(0.12f).fillHeight(true),
              item.value(),
              UiTextStyle.singleLine("default12bold", 12)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              item.tone().argb(colors),
              1f);
      addChild(label);
      addChild(value);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return measure(widthSpec, heightSpec, UiTextMeasureContext.FALLBACK);
    }

    @Override
    public MeasureResult measure(
        MeasureSpec widthSpec, MeasureSpec heightSpec, UiTextMeasureContext context) {
      int width =
          widthSpec.mode() == MeasureSpec.Mode.UNSPECIFIED ? 320 : Math.max(1, widthSpec.size());
      return UiSizing.resolve(style(), widthSpec, heightSpec, width, HEIGHT);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int w = Math.max(1, Math.round(assignedBounds.width()));
      int labelWidth = Math.max(44, Math.round(w * 0.30f));
      int valueWidth = Math.min(92, Math.max(48, Math.round(w * 0.16f)));
      UiLayoutPass.layoutChild(
          label, UiRect.of(assignedBounds.x(), assignedBounds.y(), labelWidth, 18), context);
      UiLayoutPass.layoutChild(
          value,
          UiRect.of(assignedBounds.x() + w - valueWidth, assignedBounds.y(), valueWidth, 18),
          context);
      // 轨道的实际屏幕宽度保存为节点 bounds 内的只读字段，绘制阶段与命中不重新猜测。
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      int w = Math.max(1, Math.round(bounds().width()));
      int labelWidth = Math.max(44, Math.round(w * 0.30f));
      int valueWidth = Math.min(92, Math.max(48, Math.round(w * 0.16f)));
      UiRect track =
          UiRect.of(
              bounds().x() + labelWidth + 8,
              bounds().y() + 9,
              Math.max(1, w - labelWidth - valueWidth - 16),
              7f);
      UiRoundedGlassPaintV1.fillArmor(context, track, colors.rail(), 1f, 3.5f);
      UiRoundedGlassPaintV1.fillArmor(
          context,
          UiRect.of(
              track.x(),
              track.y(),
              Math.max(3f, Math.min(track.width(), track.width() * item.progress())),
              track.height()),
          item.tone().argb(colors),
          0.92f,
          3.5f);
      super.paint(context);
    }
  }

  private static final class CoveragePanel extends UiContainer {
    private final Text title;
    private final List<UiPillV1> chips;
    private final Text note;
    private final float progress;
    private final String value;
    private final Text valueText;

    private CoveragePanel(
        String titleValue,
        List<String> chipValues,
        String noteValue,
        float progressValue,
        String valueLabel) {
      super(UiStyle.of().fillWidth(true));
      UiTheme.Colors colors = UiTheme.defaults().colors();
      title =
          new Text(
              UiStyle.weight(1f).fillHeight(true),
              titleValue,
              UiTextStyle.singleLine("insignia15LTaa", 15).ellipsize(true),
              colors.text(),
              1f);
      List<UiPillV1> created = new ArrayList<UiPillV1>();
      for (String chip : chipValues) {
        created.add(new UiPillV1(chip, colors.focus(), false, UiPillV1.DEFAULT_HEIGHT));
      }
      chips = Collections.unmodifiableList(created);
      note =
          new Text(
              UiStyle.of().fillWidth(true),
              noteValue,
              UiTextStyle.singleLine("default", 12).wrap(true, 2).ellipsize(true),
              colors.mutedText(),
              1f);
      progress = progressValue;
      value = valueLabel;
      valueText =
          new Text(
              UiStyle.of(),
              valueLabel,
              UiTextStyle.singleLine("default12bold", 13)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              colors.focus(),
              1f);
      addChild(title);
      for (UiPillV1 chip : chips) {
        addChild(chip);
      }
      addChild(note);
      if (!valueLabel.isEmpty()) {
        addChild(valueText);
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 260, 220);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + PADDING;
      int y = Math.round(assignedBounds.y()) + PADDING;
      int w = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
      UiLayoutPass.layoutChild(title, UiRect.of(x, y, w, 22), context);
      int chipY = y + 32;
      int gap = 6;
      int chipWidth =
          chips.isEmpty() ? 0 : Math.max(46, (w - gap * (chips.size() - 1)) / chips.size());
      for (int index = 0; index < chips.size(); index++) {
        UiLayoutPass.layoutChild(
            chips.get(index),
            UiRect.of(x + index * (chipWidth + gap), chipY, chipWidth, UiPillV1.DEFAULT_HEIGHT),
            context);
      }
      if (!chips.isEmpty()) {
        chipY += 34;
      }
      UiLayoutPass.layoutChild(note, UiRect.of(x, chipY + 4, w, 34), context);
      int barY = Math.max(chipY + 48, Math.round(assignedBounds.bottom()) - 50);
      UiLayoutPass.layoutChild(
          valueText,
          UiRect.of(x + w - Math.min(100, w / 3), barY + 14, Math.min(100, w / 3), 18),
          context);
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      paintPanelSurface(context, bounds(), colors.surface());
      int x = Math.round(bounds().x()) + PADDING;
      int y = Math.round(bounds().y()) + PADDING;
      int w = Math.max(1, Math.round(bounds().width()) - PADDING * 2);
      int chipBand = chips.isEmpty() ? 0 : 34;
      int barY = Math.max(y + 32 + chipBand + 48, Math.round(bounds().bottom()) - 50);
      UiRect track = UiRect.of(x, barY, w, 8f);
      UiRoundedGlassPaintV1.fillArmor(context, track, colors.rail(), 1f, 4f);
      UiRoundedGlassPaintV1.fillArmor(
          context,
          UiRect.of(track.x(), track.y(), Math.max(4f, track.width() * progress), track.height()),
          colors.focus(),
          0.92f,
          4f);
      super.paint(context);
    }
  }

  private static final class DetailPanel extends UiContainer {
    private final Text title;
    private final List<DetailRow> rows;

    private DetailPanel(String titleValue, List<CompanyResearchContentV1.DetailRowV1> values) {
      super(UiStyle.of().fillWidth(true));
      title =
          new Text(
              UiStyle.of().fillWidth(true),
              titleValue,
              UiTextStyle.singleLine("insignia15LTaa", 15).ellipsize(true),
              UiTheme.defaults().colors().text(),
              1f);
      List<DetailRow> created = new ArrayList<DetailRow>();
      for (CompanyResearchContentV1.DetailRowV1 value : values) {
        created.add(new DetailRow(value));
      }
      rows = Collections.unmodifiableList(created);
      addChild(title);
      for (DetailRow row : rows) {
        addChild(row);
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 420, 260);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + PADDING;
      int y = Math.round(assignedBounds.y()) + PADDING;
      int w = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
      UiLayoutPass.layoutChild(title, UiRect.of(x, y, w, 22), context);
      int cursor = y + 30;
      int available = Math.max(1, rows.size());
      int step =
          Math.max(
              30,
              Math.min(44, (Math.round(assignedBounds.bottom()) - PADDING - cursor) / available));
      for (DetailRow row : rows) {
        UiLayoutPass.layoutChild(row, UiRect.of(x, cursor, w, Math.max(28, step - 6)), context);
        cursor += step;
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      paintPanelSurface(context, bounds(), context.theme().colors().surfaceAlternate());
      super.paint(context);
    }
  }

  private static final class DetailRow extends UiContainer {
    private final CompanyResearchContentV1.DetailRowV1 row;
    private final Text label;
    private final Text value;
    private final Text trailing;

    private DetailRow(CompanyResearchContentV1.DetailRowV1 row) {
      super(UiStyle.of().fillWidth(true).height(34));
      this.row = Objects.requireNonNull(row, "row");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      label =
          new Text(
              UiStyle.weight(0.42f).fillHeight(true),
              row.label(),
              UiTextStyle.singleLine("insignia15LTaa", 13).ellipsize(true),
              colors.text(),
              1f);
      value =
          new Text(
              UiStyle.weight(0.30f).fillHeight(true),
              row.value(),
              UiTextStyle.singleLine("default", 12)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              colors.mutedText(),
              1f);
      trailing =
          new Text(
              UiStyle.weight(0.28f).fillHeight(true),
              row.trailing(),
              UiTextStyle.singleLine("insignia15LTaa", 13)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              row.tone().argb(colors),
              1f);
      addChild(label);
      addChild(value);
      addChild(trailing);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 360, 34);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int inset = UiBoxes.ARMOR_TEXT_INSET_WIDE;
      int x = Math.round(assignedBounds.x()) + inset;
      int w = Math.max(1, Math.round(assignedBounds.width()) - inset * 2);
      int labelWidth = Math.round(w * 0.42f);
      int valueWidth = Math.round(w * 0.30f);
      int trailingWidth = Math.max(1, w - labelWidth - valueWidth);
      UiLayoutPass.layoutChild(
          label, UiRect.of(x, assignedBounds.y(), labelWidth, assignedBounds.height()), context);
      UiLayoutPass.layoutChild(
          value,
          UiRect.of(x + labelWidth, assignedBounds.y(), valueWidth, assignedBounds.height()),
          context);
      UiLayoutPass.layoutChild(
          trailing,
          UiRect.of(
              x + labelWidth + valueWidth,
              assignedBounds.y(),
              trailingWidth,
              assignedBounds.height()),
          context);
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      UiRect surface =
          UiRect.of(bounds().x(), bounds().y() + 1, bounds().width(), bounds().height() - 2);
      // 明细行是完整信息组件而非裸文本：面层固定为 surface，尾值语义色只混入外圈，
      // 三层实体边取代“填色 + 1px 轮廓”，同时保持三列文字原有底色与对比度。
      UiRoundedGlassPaintV1.fillPanel(
          context, surface, colors.surface(), 1f, 6f, row.tone().argb(colors), 0.20f);
      super.paint(context);
    }
  }

  private static final class SummaryPanel extends UiContainer {
    private final Text title;
    private final List<SummaryRow> rows;

    private SummaryPanel(String titleValue, List<CompanyResearchContentV1.KeyValueV1> values) {
      super(UiStyle.of().fillWidth(true));
      title =
          new Text(
              UiStyle.of().fillWidth(true),
              titleValue,
              UiTextStyle.singleLine("insignia15LTaa", 15).ellipsize(true),
              UiTheme.defaults().colors().text(),
              1f);
      List<SummaryRow> created = new ArrayList<SummaryRow>();
      for (CompanyResearchContentV1.KeyValueV1 value : values) {
        created.add(new SummaryRow(value));
      }
      rows = Collections.unmodifiableList(created);
      addChild(title);
      for (SummaryRow row : rows) {
        addChild(row);
      }
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 260, 240);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int x = Math.round(assignedBounds.x()) + PADDING;
      int y = Math.round(assignedBounds.y()) + PADDING;
      int w = Math.max(1, Math.round(assignedBounds.width()) - PADDING * 2);
      UiLayoutPass.layoutChild(title, UiRect.of(x, y, w, 22), context);
      int cursor = y + 32;
      int available = Math.max(1, rows.size());
      int step =
          Math.max(
              34,
              Math.min(50, (Math.round(assignedBounds.bottom()) - PADDING - cursor) / available));
      for (SummaryRow row : rows) {
        UiLayoutPass.layoutChild(row, UiRect.of(x, cursor, w, Math.max(30, step - 8)), context);
        cursor += step;
      }
    }

    @Override
    public void paint(UiRenderContext context) {
      paintPanelSurface(context, bounds(), context.theme().colors().surfaceAlternate());
      super.paint(context);
    }
  }

  private static final class SummaryRow extends UiContainer {
    private final CompanyResearchContentV1.KeyValueV1 value;
    private final Text label;
    private final Text number;

    private SummaryRow(CompanyResearchContentV1.KeyValueV1 value) {
      super(UiStyle.of().fillWidth(true).height(36));
      this.value = Objects.requireNonNull(value, "value");
      UiTheme.Colors colors = UiTheme.defaults().colors();
      label =
          new Text(
              UiStyle.weight(0.56f).fillHeight(true),
              value.label(),
              UiTextStyle.singleLine("default", 12).ellipsize(true),
              colors.mutedText(),
              1f);
      number =
          new Text(
              UiStyle.weight(0.44f).fillHeight(true),
              value.value(),
              UiTextStyle.singleLine("default12bold", 14)
                  .alignment(UiTextAlignment.RIGHT)
                  .ellipsize(true),
              value.tone().argb(colors),
              1f);
      addChild(label);
      addChild(number);
    }

    @Override
    public MeasureResult measure(MeasureSpec widthSpec, MeasureSpec heightSpec) {
      return UiSizing.resolve(style(), widthSpec, heightSpec, 240, 36);
    }

    @Override
    protected void onLayout(UiRect assignedBounds) {
      onLayout(assignedBounds, UiTextMeasureContext.FALLBACK);
    }

    @Override
    protected void onLayout(UiRect assignedBounds, UiTextMeasureContext context) {
      int inset = UiBoxes.ARMOR_TEXT_INSET_WIDE;
      int x = Math.round(assignedBounds.x()) + inset;
      int w = Math.max(1, Math.round(assignedBounds.width()) - inset * 2);
      int labelWidth = Math.round(w * 0.56f);
      UiLayoutPass.layoutChild(
          label, UiRect.of(x, assignedBounds.y(), labelWidth, assignedBounds.height()), context);
      UiLayoutPass.layoutChild(
          number,
          UiRect.of(
              x + labelWidth,
              assignedBounds.y(),
              Math.max(1, w - labelWidth),
              assignedBounds.height()),
          context);
    }

    @Override
    public void paint(UiRenderContext context) {
      if (!bounds().isPositive()) {
        return;
      }
      UiTheme.Colors colors = context.theme().colors();
      UiRect surface =
          UiRect.of(bounds().x(), bounds().y() + 1, bounds().width(), bounds().height() - 2);
      // 摘要行与明细行共用同一压缩装甲几何；数值语义只轻染外圈，不把整块行背景染成方向色。
      UiRoundedGlassPaintV1.fillPanel(
          context, surface, colors.surface(), 1f, 6f, value.tone().argb(colors), 0.20f);
      super.paint(context);
    }
  }

  private static void paintPanelSurface(UiRenderContext context, UiRect bounds, int fill) {
    if (!bounds.isPositive()) {
      return;
    }
    // 资料面板直接使用共享实体装甲板；外圈、亮倒角与面层已有清楚层级，不再追加第二道细描边。
    UiRoundedGlassPaintV1.fillPanel(context, bounds, fill, 1f, RADIUS);
  }
}
